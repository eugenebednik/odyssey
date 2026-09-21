<?php

use App\Contracts\GeocodingProvider;
use App\Contracts\PlacesProvider;
use App\Contracts\TravelTimeProvider;
use App\Domain\Coordinates;
use App\Exceptions\UpstreamException;
use App\Integrations\Google\GoogleAuth;
use App\Integrations\Google\GooglePlaces;
use App\Integrations\Google\GoogleRoutes;
use App\Integrations\Mock\MockGeocoder;
use Firebase\JWT\JWT;
use Firebase\JWT\Key;
use Illuminate\Http\Client\Factory;
use Illuminate\Http\Client\Request;
use Illuminate\Support\Facades\Cache;
use Illuminate\Support\Facades\Http;

function serviceAccountKey(): array
{
    static $pair = null;
    $pair ??= (function () {
        $resource = openssl_pkey_new(['private_key_bits' => 2048, 'private_key_type' => OPENSSL_KEYTYPE_RSA]);
        openssl_pkey_export($resource, $private);

        return ['private' => $private, 'public' => openssl_pkey_get_details($resource)['key']];
    })();

    return [
        'type' => 'service_account',
        'project_id' => 'odyssey-prod',
        'client_email' => 'odyssey-api@odyssey-prod.iam.gserviceaccount.com',
        'private_key' => $pair['private'],
        'token_uri' => 'https://oauth2.googleapis.com/token',
        'public_key_for_test' => $pair['public'],
    ];
}

function serviceAccountAuth(?string $apiKey = null, string $preference = 'auto'): GoogleAuth
{
    return new GoogleAuth($apiKey, serviceAccountKey(), app(Factory::class), Cache::store('array'), $preference);
}

it('exchanges a signed assertion for a bearer token, once', function () {
    Http::fake(['oauth2.googleapis.com/*' => Http::response(['access_token' => 'ya29.token', 'expires_in' => 3599])]);
    $auth = serviceAccountAuth();

    expect($auth->headers())->toBe(['Authorization' => 'Bearer ya29.token', 'X-Goog-User-Project' => 'odyssey-prod'])
        ->and($auth->headers())->toHaveKey('Authorization');

    Http::assertSentCount(1);
    Http::assertSent(function (Request $request) {
        $claims = (array) JWT::decode($request['assertion'], new Key(serviceAccountKey()['public_key_for_test'], 'RS256'));

        return $request['grant_type'] === 'urn:ietf:params:oauth:grant-type:jwt-bearer'
            && $claims['iss'] === 'odyssey-api@odyssey-prod.iam.gserviceaccount.com'
            && $claims['aud'] === 'https://oauth2.googleapis.com/token'
            && $claims['scope'] === 'https://www.googleapis.com/auth/cloud-platform'
            && $claims['exp'] - $claims['iat'] === 3600;
    });
});

it('prefers the service account over the key, unless told otherwise', function () {
    Http::fake(['oauth2.googleapis.com/*' => Http::response(['access_token' => 't', 'expires_in' => 3600])]);

    expect(serviceAccountAuth('AIza-key')->usesServiceAccount())->toBeTrue()
        ->and(serviceAccountAuth('AIza-key', 'api_key')->headers())->toBe(['X-Goog-Api-Key' => 'AIza-key'])
        ->and(GoogleAuth::withApiKey('AIza-key')->headers())->toBe(['X-Goog-Api-Key' => 'AIza-key'])
        ->and((new GoogleAuth('AIza-key', null, null, null, 'service_account'))->isConfigured())->toBeFalse()
        ->and((new GoogleAuth)->isConfigured())->toBeFalse();
});

it('authenticates Places and Routes calls with the bearer token', function () {
    Http::fake([
        'oauth2.googleapis.com/*' => Http::response(['access_token' => 'ya29.token', 'expires_in' => 3600]),
        'places.googleapis.com/*' => Http::response(['places' => []]),
        'routes.googleapis.com/*' => Http::response([]),
    ]);
    $auth = serviceAccountAuth('AIza-key');

    (new GooglePlaces(app(Factory::class), $auth, 8, 'en'))->searchMany(['museum'], new Coordinates(1, 1), 1000, 20);
    (new GoogleRoutes(app(Factory::class), $auth, 8, 'en'))->matrix(new Coordinates(1, 1), 'walk', ['a' => new Coordinates(1, 1.01)]);

    Http::assertSent(fn (Request $r) => str_contains($r->url(), 'places.googleapis.com')
        && $r->hasHeader('Authorization', 'Bearer ya29.token')
        && $r->hasHeader('X-Goog-User-Project', 'odyssey-prod')
        && ! $r->hasHeader('X-Goog-Api-Key'));
    Http::assertSent(fn (Request $r) => str_contains($r->url(), 'routes.googleapis.com') && $r->hasHeader('Authorization', 'Bearer ya29.token'));
});

it('reports a failed token exchange without leaking the private key', function () {
    Http::fake(['oauth2.googleapis.com/*' => Http::response(['error' => 'invalid_grant'], 400)]);

    expect(fn () => serviceAccountAuth()->headers())->toThrow(function (UpstreamException $e) {
        expect($e->getMessage())->toContain('invalid_grant')->not->toContain('PRIVATE KEY');
    });
});

it('reads credentials as JSON, base64 or a file, and rejects anything else', function () {
    $json = json_encode(serviceAccountKey());
    $file = tempnam(sys_get_temp_dir(), 'sa');
    file_put_contents($file, $json);

    expect(GoogleAuth::parseServiceAccount($json, null)['client_email'])->toContain('odyssey-api@')
        ->and(GoogleAuth::parseServiceAccount(base64_encode($json), null)['project_id'])->toBe('odyssey-prod')
        ->and(GoogleAuth::parseServiceAccount(null, $file)['type'])->toBe('service_account')
        ->and(GoogleAuth::parseServiceAccount(null, null))->toBeNull()
        ->and(GoogleAuth::parseServiceAccount('  ', ''))->toBeNull()
        ->and(fn () => GoogleAuth::parseServiceAccount('{"type":"authorized_user"}', null))->toThrow(InvalidArgumentException::class)
        ->and(fn () => GoogleAuth::parseServiceAccount('not json', null))->toThrow(InvalidArgumentException::class)
        ->and(fn () => GoogleAuth::parseServiceAccount(null, '/nope/missing.json'))->toThrow(InvalidArgumentException::class);

    unlink($file);
});

it('goes live on a service account alone — except geocoding, which needs a key', function () {
    config([
        'odyssey.provider_mode' => 'auto',
        'odyssey.google.maps_key' => null,
        'odyssey.google.service_account_json' => json_encode(serviceAccountKey()),
    ]);
    foreach ([GoogleAuth::class, PlacesProvider::class, TravelTimeProvider::class, GeocodingProvider::class] as $binding) {
        app()->forgetInstance($binding);
    }

    expect(app(PlacesProvider::class))->toBeInstanceOf(GooglePlaces::class)
        ->and(app(TravelTimeProvider::class))->toBeInstanceOf(GoogleRoutes::class)
        ->and(app(GeocodingProvider::class))->toBeInstanceOf(MockGeocoder::class);
});
