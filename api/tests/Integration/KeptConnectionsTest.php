<?php

use App\Integrations\Http\KeepAliveHttpFactory;
use App\Integrations\Http\OutboundConnections;
use App\Octane\CloseIdleConnections;
use GuzzleHttp\Promise\Create;
use GuzzleHttp\Psr7\Response;
use Illuminate\Http\Client\Factory;
use Illuminate\Http\Client\Pool;
use Illuminate\Http\Request;
use Laravel\Octane\Events\RequestReceived;
use Laravel\Octane\Events\RequestTerminated;
use Psr\Http\Message\RequestInterface;

/*
 * Under Octane a worker keeps its connections to Google and the model provider between
 * requests. These tests hold that in place: every outbound call goes through one kept handler,
 * pools included, and a worker that has been idle closes its connections before using them.
 */

/**
 * Connections whose handler answers by itself and counts: how often a handler was built
 * (a new one means new connections) and which calls went through it.
 *
 * @return array{OutboundConnections, object{built: int, calls: list<string>}}
 */
function countedConnections(float $maxIdleSeconds = 30.0): array
{
    $seen = new class
    {
        public int $built = 0;

        /** @var list<string> */
        public array $calls = [];
    };

    $connections = new OutboundConnections($maxIdleSeconds, function () use ($seen) {
        $seen->built++;

        return function (RequestInterface $request, array $options) use ($seen) {
            $seen->calls[] = $request->getMethod().' '.$request->getUri();

            return Create::promiseFor(new Response(200, ['Content-Type' => 'application/json'], '{"ok":true}'));
        };
    });

    return [$connections, $seen];
}

it('gives the application the HTTP client that keeps its connections', function () {
    expect(app(Factory::class))->toBeInstanceOf(KeepAliveHttpFactory::class)
        ->and(app(OutboundConnections::class))->toBe(app(OutboundConnections::class));
});

it('sends every call through the one kept handler', function () {
    [$connections, $seen] = countedConnections();
    $http = new KeepAliveHttpFactory($connections);

    $http->timeout(5)->get('https://places.example/search')->throw();
    $http->withToken('secret')->asJson()->post('https://llm.example/responses', ['q' => 1])->throw();
    $http->timeout(5)->get('https://places.example/search')->throw();

    expect($seen->built)->toBe(1)
        ->and($seen->calls)->toBe([
            'GET https://places.example/search',
            'POST https://llm.example/responses',
            'GET https://places.example/search',
        ]);
});

it('sends pooled calls through the kept handler too', function () {
    [$connections, $seen] = countedConnections();
    $http = new KeepAliveHttpFactory($connections);

    foreach ([1, 2] as $round) {
        $responses = $http->pool(fn (Pool $pool) => [
            $pool->asJson()->post('https://places.example/search', ['q' => 'museum']),
            $pool->asJson()->post('https://places.example/search', ['q' => 'cafe']),
        ]);

        expect($responses[0]->json('ok'))->toBeTrue()->and($responses[1]->json('ok'))->toBeTrue();
    }

    expect($seen->built)->toBe(1)->and($seen->calls)->toHaveCount(4);
});

it('still lets a test fake the answers', function () {
    [$connections, $seen] = countedConnections();
    $http = new KeepAliveHttpFactory($connections);
    $http->fake(['*' => $http->response(['faked' => true])]);

    expect($http->get('https://places.example/search')->json('faked'))->toBeTrue()
        ->and($seen->built)->toBe(0);
});

it('keeps the connections while the worker is in use and closes them once it has been idle', function () {
    [$connections, $seen] = countedConnections(maxIdleSeconds: 30.0);
    $http = new KeepAliveHttpFactory($connections);
    $second = 10 ** 9;

    $connections->touch(1000.0, 0);
    $http->get('https://places.example/a');

    // 10 seconds later, on both clocks: kept.
    expect($connections->wokeUpStale(1010.0, 10 * $second))->toBeFalse();
    $http->get('https://places.example/b');
    expect($seen->built)->toBe(1);

    // The machine was suspended: the wall clock is 2 hours on, the monotonic clock 5 seconds.
    expect($connections->wokeUpStale(1010.0 + 7200, 15 * $second))->toBeTrue();
    $http->get('https://places.example/c');
    expect($seen->built)->toBe(2);

    // The wall clock has not been set yet after waking; the idle time before the suspension shows
    // on the monotonic clock alone.
    $connections->touch(9000.0, 100 * $second);
    expect($connections->wokeUpStale(9001.0, 131 * $second))->toBeTrue();
    $http->get('https://places.example/d');
    expect($seen->built)->toBe(3);

    // And a clock that was set back is not mistaken for idle time.
    $connections->touch(9000.0, 200 * $second);
    expect($connections->wokeUpStale(8000.0, 201 * $second))->toBeFalse();
});

it('closes the database connection of a worker that has been idle, and only then', function () {
    [$connections] = countedConnections(maxIdleSeconds: 30.0);
    app()->instance(OutboundConnections::class, $connections);

    $database = app('db');
    $request = Request::create('/v1/trips', 'POST');
    $listener = new CloseIdleConnections;

    $database->connection()->getPdo();
    $listener->handle(new RequestReceived(app(), app(), $request));
    expect($database->connection()->getRawPdo())->not->toBeNull();

    // The request ends, and the next one arrives 31 seconds later.
    $listener->handle(new RequestTerminated(app(), app(), $request, response('ok')));
    $connections->touch(microtime(true) - 31, hrtime(true));
    $listener->handle(new RequestReceived(app(), app(), $request));
    expect($database->connection()->getRawPdo())->toBeNull();
});

it('does not count a health check as use of the worker', function () {
    [$connections, $seen] = countedConnections(maxIdleSeconds: 30.0);
    app()->instance(OutboundConnections::class, $connections);
    $http = new KeepAliveHttpFactory($connections);
    $listener = new CloseIdleConnections;
    $check = Request::create('/healthz');

    // The last request ended 35 seconds ago, and a health check arrives.
    $http->get('https://places.example/a');
    $connections->touch(microtime(true) - 35, hrtime(true));
    $listener->handle(new RequestReceived(app(), app(), $check));
    $listener->handle(new RequestTerminated(app(), app(), $check, response('ok')));

    // The check closed nothing...
    $http->get('https://places.example/b');
    expect($seen->built)->toBe(1);

    // ...and did not restart the idle time: the next request still finds the worker idle.
    $listener->handle(new RequestReceived(app(), app(), Request::create('/v1/venues/search', 'POST')));
    $http->get('https://places.example/c');
    expect($seen->built)->toBe(2);
});

it('is wired into Octane: the handler outlives a request, and both events reach the listener', function () {
    expect(config('octane.warm'))->toContain(OutboundConnections::class)
        ->and(config('octane.listeners')[RequestReceived::class])->toContain(CloseIdleConnections::class)
        ->and(config('octane.listeners')[RequestTerminated::class])->toContain(CloseIdleConnections::class);
});

it('reuses one real connection where Laravel on its own opens a new one per call', function () {
    $server = proc_open([PHP_BINARY, __DIR__.'/../Support/keep-alive-server.php'], [1 => ['pipe', 'w'], 2 => ['pipe', 'w']], $pipes);
    $address = trim((string) fgets($pipes[1]));

    try {
        expect($address)->toStartWith('127.0.0.1:');

        // What the server counts for Laravel's client as it comes: a connection per call.
        $default = new Factory;
        $before = $default->timeout(5)->get("http://$address/")->json('connections');
        expect($default->timeout(5)->get("http://$address/")->json('connections'))->toBe($before + 1);

        // The application's client: the first call opens a connection, the next two use it.
        $http = app(Factory::class);
        $opened = $http->timeout(5)->get("http://$address/")->json('connections');
        expect($opened)->toBe($before + 2)
            ->and($http->timeout(5)->get("http://$address/")->json('connections'))->toBe($opened)
            ->and($http->timeout(5)->get("http://$address/")->json('connections'))->toBe($opened);

        // Closed on request, the next call opens a new one.
        app(OutboundConnections::class)->close();
        expect($http->timeout(5)->get("http://$address/")->json('connections'))->toBe($opened + 1);
    } finally {
        proc_terminate($server);
        proc_close($server);
    }
});
