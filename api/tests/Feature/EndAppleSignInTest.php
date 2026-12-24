<?php

use App\Integrations\Identity\AppleRevoker;
use App\Integrations\Identity\OidcVerifier;
use App\Models\User;
use App\Services\AccountService;
use Firebase\JWT\JWT;
use Firebase\JWT\Key;
use Illuminate\Contracts\Cache\Repository as Cache;
use Illuminate\Foundation\Testing\RefreshDatabase;
use Illuminate\Http\Client\Factory;
use Illuminate\Http\Client\Request;
use Illuminate\Support\Facades\Http;

uses(RefreshDatabase::class);

const TOKEN_URL = 'https://appleid.apple.com/auth/token';
const REVOKE_URL = 'https://appleid.apple.com/auth/revoke';

/** @return array{private: string, public: string} */
function ecKey(): array
{
    static $keys = null;

    return $keys ??= (function (): array {
        $key = openssl_pkey_new(['private_key_type' => OPENSSL_KEYTYPE_EC, 'curve_name' => 'prime256v1']);
        openssl_pkey_export($key, $private);

        return ['private' => $private, 'public' => openssl_pkey_get_details($key)['key']];
    })();
}

/** Apple as it is, with one signing key of its own; what it answers to an exchange and a revocation can be changed. */
function apple(string $key = '', mixed $token = null, mixed $revoked = null): void
{
    $details = openssl_pkey_get_details(openssl_pkey_get_private(ecKey()['private']))['ec'];
    $part = fn (string $of) => rtrim(strtr(base64_encode(str_pad($details[$of], 32, "\0", STR_PAD_LEFT)), '+/', '-_'), '=');
    Http::fake([
        'https://appleid.apple.com/auth/keys' => Http::response(['keys' => [['kty' => 'EC', 'crv' => 'P-256', 'alg' => 'ES256', 'use' => 'sig', 'kid' => 'apple-1', 'x' => $part('x'), 'y' => $part('y')]]]),
        TOKEN_URL => $token ?? Http::response(['access_token' => 'a', 'refresh_token' => 'r-1']),
        REVOKE_URL => $revoked ?? Http::response(''),
    ]);
    $verifier = new OidcVerifier(app(Factory::class), app(Cache::class), 'apple', ['https://appleid.apple.com'], ['com.example.app', 'com.example.app.web'], 'https://appleid.apple.com/auth/keys');
    app()->instance(AccountService::class, new AccountService(
        ['apple' => $verifier], new AppleRevoker(app(Factory::class), $verifier, 'TEAM', 'KEY', $key, 'https://odyssey.example/'),
    ));
}

function appleToken(string $subject = 'sub-1', string $audience = 'com.example.app'): string
{
    return JWT::encode(['iss' => 'https://appleid.apple.com', 'aud' => $audience, 'sub' => $subject, 'iat' => time(), 'exp' => time() + 600], ecKey()['private'], 'ES256', 'apple-1');
}

/** @return array<string, string> */
function signedInWithApple(): array
{
    $token = test()->postJson('/v1/auth/sign-in', ['provider' => 'apple', 'idToken' => appleToken()], bearer())->assertCreated()->json('token');

    return ['Authorization' => "Bearer $token"];
}

it('says whether deleting the account starts with Apple', function () {
    apple(ecKey()['private']);
    test()->getJson('/v1/me', signedInWithApple())->assertOk()->assertJsonPath('confirmsWithApple', true);

    apple();
    test()->getJson('/v1/me', signedInWithApple())->assertOk()->assertJsonPath('confirmsWithApple', false);
});

it('deletes the account, and ends the sign-in at Apple with a token it keeps nowhere', function (string $key, string $audience, ?string $returnUrl) {
    apple($key);
    $headers = signedInWithApple();

    test()->deleteJson('/v1/me', ['apple' => ['authorizationCode' => 'code-1', 'identityToken' => appleToken(audience: $audience)]], $headers)
        ->assertOk()->assertExactJson(['deleted' => true, 'signInEnded' => true]);

    expect(User::count())->toBe(0);
    Http::assertSent(function (Request $request) use ($audience, $returnUrl) {
        if ($request->url() !== TOKEN_URL) {
            return false;
        }
        $claims = (array) JWT::decode($request['client_secret'], new Key(ecKey()['public'], 'ES256'));

        return $request['code'] === 'code-1' && $request['grant_type'] === 'authorization_code' && $request['client_id'] === $audience
            && ($request->data()['redirect_uri'] ?? null) === $returnUrl
            && $claims['iss'] === 'TEAM' && $claims['sub'] === $audience && $claims['aud'] === 'https://appleid.apple.com' && $claims['exp'] - $claims['iat'] === 300;
    });
    Http::assertSent(fn (Request $request) => $request->url() === REVOKE_URL && $request['token'] === 'r-1'
        && $request['token_type_hint'] === 'refresh_token' && $request['client_id'] === $audience);
})->with([
    'the app, with the key as it is' => fn () => [ecKey()['private'], 'com.example.app', null],
    'the website, with the key in base64' => fn () => [base64_encode(ecKey()['private']), 'com.example.app.web', 'https://odyssey.example/'],
]);

it('deletes the account whatever is wrong at Apple, and says so', function (Closure $sent, mixed $token = null, mixed $revoked = null, string $key = 'good') {
    apple($key === 'good' ? ecKey()['private'] : $key, $token, $revoked);
    $headers = signedInWithApple();

    test()->deleteJson('/v1/me', $sent(), $headers)->assertOk()->assertExactJson(['deleted' => true, 'signInEnded' => false]);

    expect(User::count())->toBe(0);
    if ($revoked === null) {
        Http::assertNotSent(fn (Request $request) => $request->url() === REVOKE_URL);
    }
})->with([
    'nothing was sent along' => fn () => [fn () => []],
    'something else was sent along' => fn () => [fn () => ['apple' => 'yes']],
    'another Apple account confirmed it' => fn () => [fn () => ['apple' => ['authorizationCode' => 'c', 'identityToken' => appleToken('somebody-else')]]],
    'a token nobody signed' => fn () => [fn () => ['apple' => ['authorizationCode' => 'c', 'identityToken' => 'made-up']]],
    'a code that is no good any more' => fn () => [confirmed(...), Http::response(['error' => 'invalid_grant'], 400)],
    'a revocation that is refused' => fn () => [confirmed(...), null, Http::response(['error' => 'invalid_client'], 400)],
    'a key that is none' => fn () => [confirmed(...), null, null, 'not a key'],
    'no key' => fn () => [confirmed(...), null, null, ''],
]);

/** @return array<string, mixed> */
function confirmed(): array
{
    return ['apple' => ['authorizationCode' => 'c', 'identityToken' => appleToken()]];
}

it('has nothing to end for an account from Google', function () {
    $token = test()->postJson('/v1/auth/sign-in', ['provider' => 'google', 'idToken' => 'mock:ana'], bearer())->json('token');
    $headers = ['Authorization' => "Bearer $token"];

    test()->getJson('/v1/me', $headers)->assertOk()->assertJsonPath('confirmsWithApple', false);
    test()->deleteJson('/v1/me', [], $headers)->assertOk()->assertExactJson(['deleted' => true]);
});
