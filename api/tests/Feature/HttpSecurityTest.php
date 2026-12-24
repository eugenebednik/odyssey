<?php

use App\Http\Middleware\AuthenticateSession;
use Illuminate\Support\Facades\Route;

describe('error envelope', function () {
    it('answers unknown routes with JSON, even for browsers', function () {
        $this->get('/nope', ['Accept' => 'text/html'])
            ->assertNotFound()
            ->assertHeader('Content-Type', 'application/json')
            ->assertExactJson(['error' => ['code' => 'not_found', 'message' => 'The requested resource does not exist.']]);
    });

    it('rejects the wrong HTTP method', function () {
        $this->getJson('/v1/venues/search')->assertStatus(405)->assertJsonPath('error.code', 'method_not_allowed');
    });

    it('rejects malformed JSON', function () {
        $this->call('POST', '/v1/session', [], [], [], ['CONTENT_TYPE' => 'application/json'], '{"client": ')
            ->assertStatus(400)
            ->assertJsonPath('error.code', 'bad_request');
    });

    it('rejects non-JSON bodies', function () {
        $this->call('POST', '/v1/session', [], [], [], ['CONTENT_TYPE' => 'application/x-www-form-urlencoded'], 'client=web')
            ->assertStatus(415)
            ->assertJsonPath('error.code', 'unsupported_media_type');
    });

    it('rejects oversized bodies before doing any work', function () {
        $this->call('POST', '/v1/session', [], [], [], ['CONTENT_TYPE' => 'application/json'],
            json_encode(['client' => 'web', 'padding' => str_repeat('x', 33_000)]))
            ->assertStatus(413)
            ->assertJsonPath('error.code', 'payload_too_large');
    });

    it('hides internals on unexpected failures', function () {
        Route::post('/v1/boom', fn () => throw new RuntimeException('db password is hunter2'))->middleware('api');

        $response = $this->postJson('/v1/boom')->assertStatus(500);

        expect($response->json())->toBe(['error' => ['code' => 'server_error', 'message' => 'Something went wrong.']])
            ->and($response->getContent())->not->toContain('hunter2')->not->toContain('RuntimeException');
    });
});

describe('security headers', function () {
    it('hardens successful responses', function () {
        $response = $this->getJson('/healthz');

        expect($response->headers->get('Cache-Control'))->toContain('no-store');
        $response->assertHeader('X-Content-Type-Options', 'nosniff')
            ->assertHeader('X-Frame-Options', 'DENY')
            ->assertHeader('Referrer-Policy', 'no-referrer')
            ->assertHeader('Content-Security-Policy', "default-src 'none'; frame-ancestors 'none'")
            ->assertHeaderMissing('X-Powered-By')
            ->assertHeaderMissing('Set-Cookie');
    });

    it('hardens error responses too', function () {
        $response = $this->postJson('/v1/venues/search', []);

        expect($response->status())->toBe(401)
            ->and($response->headers->get('Cache-Control'))->toContain('no-store');
        $response->assertHeader('X-Content-Type-Options', 'nosniff');
    });

    it('only sends HSTS over HTTPS', function () {
        $this->getJson('/healthz')->assertHeaderMissing('Strict-Transport-Security');
        $this->getJson('https://localhost/healthz')->assertHeader('Strict-Transport-Security');
    });
});

describe('CORS', function () {
    $preflight = fn (string $origin) => test()->call('OPTIONS', '/v1/venues/search', [], [], [], [
        'HTTP_ORIGIN' => $origin,
        'HTTP_ACCESS_CONTROL_REQUEST_METHOD' => 'POST',
        'HTTP_ACCESS_CONTROL_REQUEST_HEADERS' => 'authorization,content-type',
    ]);

    it('allows the configured web origin', function () use ($preflight) {
        $response = $preflight('http://localhost:3000');

        expect($response->getStatusCode())->toBe(204)
            ->and($response->headers->get('Access-Control-Allow-Origin'))->toBe('http://localhost:3000')
            ->and(strtolower($response->headers->get('Access-Control-Allow-Headers')))->toContain('authorization')
            ->and($response->headers->get('Access-Control-Allow-Credentials'))->toBeNull();
    });

    it('lets the website use every method the contract has', function () use ($preflight) {
        $allowed = $preflight('http://localhost:3000')->headers->get('Access-Control-Allow-Methods');

        foreach (Route::getRoutes()->getRoutes() as $route) {
            foreach (array_diff($route->methods(), ['HEAD']) as $method) {
                expect($allowed)->toContain($method);
            }
        }
    });

    it('does not allow other origins', function () use ($preflight) {
        // With a single allowed origin the header is static; what matters is that
        // it never echoes (or wildcards) a foreign origin, so the browser blocks it.
        expect($preflight('https://evil.example')->headers->get('Access-Control-Allow-Origin'))
            ->not->toBe('https://evil.example')
            ->not->toBe('*');
    });
});

describe('rate limiting', function () {
    it('throttles session creation per IP', function () {
        config(['odyssey.rate_limits.session' => 3]);

        foreach (range(1, 3) as $i) {
            $this->postJson('/v1/session', ['client' => 'web'])->assertCreated();
        }

        $this->postJson('/v1/session', ['client' => 'web'])
            ->assertStatus(429)
            ->assertJsonPath('error.code', 'rate_limited')
            ->assertHeader('Retry-After');

        // another client is unaffected
        $this->withServerVariables(['REMOTE_ADDR' => '198.51.100.7'])
            ->postJson('/v1/session', ['client' => 'web'])->assertCreated();
    });

    it('throttles the expensive search endpoint separately', function () {
        config(['odyssey.rate_limits.search' => 2]);
        $headers = bearer();

        $this->postJson('/v1/venues/search', searchBody(), $headers)->assertOk();
        $this->postJson('/v1/venues/search', searchBody(), $headers)->assertOk();
        $this->postJson('/v1/venues/search', searchBody(), $headers)->assertStatus(429);

        // cheap endpoints still work
        $this->postJson('/v1/locations/search', ['query' => 'Porto'], $headers)->assertOk();
    });

    // Trip traffic is limited per member rather than per IP; those tests live beside the
    // rest of the group-trip behaviour, in GroupTripTest.

    it('ignores spoofed forwarding headers unless the proxy is trusted', function () {
        config(['odyssey.rate_limits.session' => 1]);

        $this->postJson('/v1/session', ['client' => 'web'], ['X-Forwarded-For' => '1.1.1.1'])->assertCreated();
        $this->postJson('/v1/session', ['client' => 'web'], ['X-Forwarded-For' => '2.2.2.2'])->assertStatus(429);
    });
});

it('protects every v1 route except session creation', function () {
    $unprotected = collect(Route::getRoutes())
        ->filter(fn ($route) => str_starts_with($route->uri(), 'v1/'))
        ->reject(fn ($route) => in_array(AuthenticateSession::class, $route->gatherMiddleware(), true))
        ->map->uri()->sort()->values()->all();

    // The legal notice is public on purpose; everything else needs a token.
    expect($unprotected)->toBe(['v1/legal', 'v1/session']);
});

// A browser cannot send the trip pass, or a PUT, unless CORS says so. When it cannot, every
// group-trip request surfaces as "can't reach Odyssey" — which is what happened the first time.
it('lets a browser send the methods and headers group trips need', function () {
    expect(config('cors.allowed_methods'))->toContain('PUT', 'DELETE')
        ->and(config('cors.allowed_headers'))->toContain('X-Trip-Token');

    $this->call('OPTIONS', '/v1/trips/K7M2PQ4T', [], [], [], [
        'HTTP_ORIGIN' => 'http://localhost:3000',
        'HTTP_ACCESS_CONTROL_REQUEST_METHOD' => 'PUT',
        'HTTP_ACCESS_CONTROL_REQUEST_HEADERS' => 'x-trip-token,authorization,content-type',
    ])->assertSuccessful()->assertHeader('Access-Control-Allow-Origin', 'http://localhost:3000');
});

it('exposes no routes beyond the contract', function () {
    $routes = collect(Route::getRoutes())->map(fn ($route) => implode('|', $route->methods()).' '.$route->uri())->sort()->values()->all();

    expect($routes)->toBe([
        'DELETE v1/me',
        'DELETE v1/plans/saved/{plan}',
        'DELETE v1/trips/{code}',
        'DELETE v1/trips/{code}/me',
        'DELETE v1/trips/{code}/me/position',
        'DELETE v1/trips/{code}/members/{member}',
        'DELETE v1/trips/{code}/members/{member}/block',
        'DELETE v1/trips/{code}/members/{member}/reports',
        'DELETE v1/trips/{code}/plan',
        'DELETE v1/trips/{code}/plan/reports',
        'GET|HEAD healthz',
        'GET|HEAD v1/legal',
        'GET|HEAD v1/me',
        'GET|HEAD v1/plans/saved',
        'GET|HEAD v1/plans/shared/{id}',
        'GET|HEAD v1/trips',
        'GET|HEAD v1/trips/{code}',
        'GET|HEAD v1/trips/{code}/open',
        'PATCH v1/trips/{code}',
        'POST v1/auth/sign-in',
        'POST v1/context',
        'POST v1/locations/reverse',
        'POST v1/locations/search',
        'POST v1/plans',
        'POST v1/plans/pdf',
        'POST v1/plans/saved',
        'POST v1/plans/shared',
        'POST v1/session',
        'POST v1/travel-times',
        'POST v1/trips',
        'POST v1/trips/{code}/join',
        'POST v1/trips/{code}/me/route',
        'POST v1/trips/{code}/members/{member}/reports',
        'POST v1/trips/{code}/plan/reports',
        'POST v1/venues/search',
        'PUT v1/trips/{code}/me/position',
        'PUT v1/trips/{code}/members/{member}/block',
        'PUT v1/trips/{code}/plan',
    ]);
});

it('lets the browser read the PDF filename across origins', function () {
    $plan = $this->postJson('/v1/plans', planBody(), bearer())->json();

    $response = $this->postJson('/v1/plans/pdf', ['units' => 'metric', 'plan' => $plan], bearer() + ['Origin' => 'http://localhost:3000'])->assertOk();

    expect($response->headers->get('Access-Control-Expose-Headers'))->toContain('Content-Disposition');
});
