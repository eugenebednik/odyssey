<?php

use Anthropic\Client;
use Anthropic\Core\BaseClient;
use App\Contracts\LlmProvider;
use App\Domain\LocalDateTime;
use App\Domain\SearchPlan;
use App\Exceptions\UpstreamException;
use App\Integrations\Anthropic\ClaudeLlm;
use App\Integrations\Llm\Prompts;
use GuzzleHttp\Client as Guzzle;
use GuzzleHttp\Exception\ConnectException;
use GuzzleHttp\Handler\MockHandler;
use GuzzleHttp\HandlerStack;
use GuzzleHttp\Middleware;
use GuzzleHttp\Psr7\Request;
use GuzzleHttp\Psr7\Response;

/** A ClaudeLlm whose HTTP layer is scripted; $history collects what was sent. */
function claude(array $responses, array &$history = [], string $effort = 'medium'): ClaudeLlm
{
    $stack = HandlerStack::create(new MockHandler($responses));
    $stack->push(Middleware::history($history));

    $client = new Client(apiKey: 'sk-ant-test-key', requestOptions: [
        'maxRetries' => 0,
        'transporter' => new Guzzle(['handler' => $stack, 'http_errors' => false]),
    ]);

    return new ClaudeLlm($client, 'claude-sonnet-5-6', $effort, 2048, 4);
}

function claudeReply(array $json, string $stopReason = 'end_turn', array $leadingBlocks = []): Response
{
    return new Response(200, ['Content-Type' => 'application/json'], json_encode([
        'id' => 'msg_01', 'type' => 'message', 'role' => 'assistant', 'model' => 'claude-sonnet-5-6',
        'content' => [...$leadingBlocks, ['type' => 'text', 'text' => json_encode($json)]],
        'stop_reason' => $stopReason, 'stop_sequence' => null,
        'usage' => ['input_tokens' => 10, 'output_tokens' => 10],
    ]));
}

$at = LocalDateTime::parse('2026-09-20T14:20');

it('plans with Claude Sonnet using schema-constrained output', function () use ($at) {
    $history = [];
    $plan = claude([claudeReply(['intentKey' => 'eating', 'intentLabel' => 'Eating · now', 'searches' => ['seafood restaurant']])], $history)
        ->plan('restaurants that serve fish', $at, 'Romulus');

    expect($plan->intentKey)->toBe('eating')->and($plan->searches)->toBe(['seafood restaurant']);

    $request = $history[0]['request'];
    $body = json_decode((string) $request->getBody(), true);

    expect((string) $request->getUri())->toBe('https://api.anthropic.com/v1/messages')
        // SDK 1.x sends the key as a bearer token, and speaks API version 2026-10-21.
        ->and($request->getHeaderLine('authorization'))->toBe('Bearer sk-ant-test-key')
        ->and($request->hasHeader('x-api-key'))->toBeFalse()
        ->and($request->getHeaderLine('anthropic-version'))->toBe('2026-10-21')
        ->and($body['model'])->toBe('claude-sonnet-5-6')
        ->and($body['max_tokens'])->toBe(2048)
        ->and($body['output_config']['effort'])->toBe('medium')
        ->and($body['output_config']['format'])->toBe(['type' => 'json_schema', 'schema' => Prompts::planSchema()])
        ->and($body['system'])->toContain('planning step')
        ->and($body['messages'][0]['content'])->toContain('<traveller_request>restaurants that serve fish</traveller_request>')
        // no legacy / rejected parameters: 2026-10-21 answers 400 to any sampling parameter
        ->and($body)->not->toHaveKeys(['temperature', 'top_p', 'top_k', 'thinking']);
});

it('skips thinking blocks and keeps only venues it was offered', function () use ($at) {
    $candidates = [['id' => 'a', 'name' => 'A', 'statusRank' => 0, 'score' => 1], ['id' => 'b', 'name' => 'B', 'statusRank' => 0, 'score' => 1]];
    $reply = claudeReply(
        ['summary' => 'Two options.', 'picks' => [['id' => 'b', 'kind' => 'Cafe', 'blurb' => 'Open now.'], ['id' => 'ghost', 'kind' => 'x', 'blurb' => 'x']]],
        leadingBlocks: [['type' => 'thinking', 'thinking' => '', 'signature' => 'sig']],
    );

    $curation = claude([$reply])->curate('coffee', new SearchPlan('eating', 'Eating · now', ['cafe']), $at, null, $candidates, 5);

    expect(array_column($curation->picks, 'id'))->toBe(['b'])->and($curation->summary)->toBe('Two options.');
});

it('omits effort when configured empty', function () use ($at) {
    $history = [];
    claude([claudeReply(['intentKey' => 'other', 'intentLabel' => 'x', 'searches' => ['park']])], $history, effort: '')->plan('x', $at, null);

    expect(json_decode((string) $history[0]['request']->getBody(), true)['output_config'])->not->toHaveKey('effort');
});

it('turns failures into upstream errors without leaking the key', function (Closure $response, string $message) use ($at) {
    expect(fn () => claude([$response()])->plan('food', $at, null))
        ->toThrow(function (UpstreamException $e) use ($message) {
            expect($e->getMessage())->toContain($message)->not->toContain('sk-ant-test-key');
        });
})->with([
    'rate limited' => [fn () => new Response(429, [], json_encode(['type' => 'error', 'error' => ['type' => 'rate_limit_error', 'message' => 'slow down']])), 'HTTP 429 rate_limit_error'],
    'bad key' => [fn () => new Response(401, [], json_encode(['type' => 'error', 'error' => ['type' => 'authentication_error', 'message' => 'invalid x-api-key']])), 'HTTP 401 authentication_error'],
    'overloaded' => [fn () => new Response(529, [], json_encode(['type' => 'error', 'error' => ['type' => 'overloaded_error', 'message' => 'busy']])), 'HTTP 529'],
    'network' => [fn () => new ConnectException('timed out', new Request('POST', 'https://api.anthropic.com/v1/messages')), 'Connection failed'],
    'refusal' => [fn () => claudeReply([], 'refusal'), 'refused'],
    // The SDK itself rejects output cut off mid-JSON; either way it must surface as an upstream error.
    'truncated' => [fn () => new Response(200, [], json_encode(['id' => 'm', 'type' => 'message', 'role' => 'assistant', 'model' => 'claude-sonnet-5-6', 'content' => [['type' => 'text', 'text' => '{"intentKey":"eat']], 'stop_reason' => 'max_tokens', 'stop_sequence' => null, 'usage' => ['input_tokens' => 1, 'output_tokens' => 1]])), '[claude]'],
]);

it('sends the workspace header only when one is configured', function () {
    config(['odyssey.provider_mode' => 'auto', 'odyssey.llm.provider' => 'claude', 'odyssey.anthropic.key' => 'sk-ant-x']);

    $header = function (?string $workspace): ?string {
        config(['odyssey.anthropic.workspace_id' => $workspace]);
        app()->forgetInstance(LlmProvider::class);

        $llm = app(LlmProvider::class);
        $client = (new ReflectionProperty(ClaudeLlm::class, 'client'))->getValue($llm);
        $options = (new ReflectionProperty(BaseClient::class, 'options'))->getValue($client);

        return $options->extraHeaders['anthropic-workspace-id'] ?? null;
    };

    expect($header('wrkspc_123'))->toBe('wrkspc_123')
        ->and($header(null))->toBeNull()
        ->and($header(''))->toBeNull();
});
