<?php

use App\Services\TokenService;
use Firebase\JWT\JWT;
use Firebase\JWT\Key;
use Illuminate\Support\Carbon;

it('reports health without authentication', function () {
    $this->getJson('/healthz')->assertOk()->assertExactJson(['status' => 'ok']);
});

it('issues an anonymous session token', function (string $client) {
    Carbon::setTestNow('2026-09-20 14:20:00');

    $response = $this->postJson('/v1/session', ['client' => $client])->assertCreated();

    expect($response->json('tokenType'))->toBe('Bearer')
        ->and($response->json('expiresAt'))->toBe('2026-09-20T15:20:00Z')
        // The response says nothing about the caller. signInProviders describes the
        // deployment, not the person: which sign-in buttons are worth showing at all.
        ->and(array_keys($response->json()))->toBe(['token', 'tokenType', 'expiresAt', 'signInProviders']);

    $claims = app(TokenService::class)->verify($response->json('token'));
    expect($claims['cli'])->toBe($client)
        ->and($claims['iss'])->toBe('odyssey-api')
        ->and($claims['exp'] - $claims['iat'])->toBe(3600);
})->with(['web', 'ios', 'android']);

it('never reuses a session subject', function () {
    $subject = fn () => app(TokenService::class)->verify($this->postJson('/v1/session', ['client' => 'web'])->json('token'))['sub'];

    expect($subject())->not->toBe($subject());
});

it('validates the client', function (array $body) {
    $this->postJson('/v1/session', $body)
        ->assertStatus(422)
        ->assertJsonPath('error.code', 'validation_failed')
        ->assertJsonStructure(['error' => ['details' => ['client']]]);
})->with([
    'missing' => [[]],
    'unknown' => [['client' => 'windows-phone']],
    'wrong type' => [['client' => ['web']]],
]);

it('rejects protected endpoints without a token', function (string $path) {
    $this->postJson($path, [])->assertStatus(401)->assertJsonPath('error.code', 'unauthenticated');
})->with(['/v1/venues/search', '/v1/locations/search', '/v1/locations/reverse', '/v1/context', '/v1/travel-times', '/v1/plans', '/v1/plans/pdf']);

it('rejects malformed and forged tokens', function (Closure $token) {
    $this->postJson('/v1/context', [], ['Authorization' => 'Bearer '.$token()])
        ->assertStatus(401)
        ->assertJsonPath('error.code', 'unauthenticated');
})->with([
    'garbage' => [fn () => 'not-a-jwt'],
    'signed with another secret' => [fn () => JWT::encode(
        ['iss' => 'odyssey-api', 'aud' => 'odyssey-client', 'exp' => time() + 600], str_repeat('x', 40), 'HS256',
    )],
    'alg none' => [fn () => rtrim(strtr(base64_encode('{"typ":"JWT","alg":"none"}'), '+/', '-_'), '=')
        .'.'.rtrim(strtr(base64_encode('{"iss":"odyssey-api","aud":"odyssey-client","exp":9999999999}'), '+/', '-_'), '=').'.'],
    'wrong audience' => [function () {
        $secret = hash_hmac('sha256', 'odyssey-session-tokens', (string) config('app.key'));

        return JWT::encode(['iss' => 'odyssey-api', 'aud' => 'someone-else', 'exp' => time() + 600], $secret, 'HS256');
    }],
]);

it('tells clients when their token expired so they can refresh', function () {
    // Issued three hours ago with a one-hour lifetime.
    Carbon::setTestNow(now()->subHours(3));
    $stale = $this->postJson('/v1/session', ['client' => 'web'])->json('token');
    Carbon::setTestNow();

    $this->postJson('/v1/context', [], ['Authorization' => "Bearer $stale"])
        ->assertStatus(401)
        ->assertJsonPath('error.code', 'token_expired');
});

it('refuses short signing secrets', function () {
    expect(fn () => new TokenService('too-short', 3600, 'a', 'b'))->toThrow(RuntimeException::class);
});

it('uses an explicit session secret when configured', function () {
    config(['odyssey.session.secret' => str_repeat('s', 48)]);
    app()->forgetInstance(TokenService::class);

    $token = $this->postJson('/v1/session', ['client' => 'ios'])->json('token');

    expect((array) JWT::decode($token, new Key(str_repeat('s', 48), 'HS256')))->toHaveKey('sub');
});
