<?php

namespace App\Integrations\Google;

use App\Contracts\ContextProvider;
use App\Domain\Coordinates;
use DateTimeZone;
use Illuminate\Http\Client\Factory as Http;
use Illuminate\Support\Facades\Log;
use Throwable;

/**
 * Google Maps Platform Weather API — current conditions. Weather is decoration
 * on the idle screen, so any failure degrades to nulls instead of an error.
 */
class GoogleWeather implements ContextProvider
{
    private const ENDPOINT = 'https://weather.googleapis.com/v1/currentConditions:lookup';

    private readonly GoogleAuth $auth;

    public function __construct(
        private readonly Http $http,
        GoogleAuth|string $auth,
        private readonly float $timeout,
        private readonly string $language,
    ) {
        $this->auth = is_string($auth) ? GoogleAuth::withApiKey($auth) : $auth;
    }

    public function conditions(Coordinates $coordinates): array
    {
        $empty = ['temperatureC' => null, 'condition' => null, 'timeZone' => null];

        try {
            $response = $this->http
                ->withHeaders($this->auth->headers())
                ->timeout($this->timeout)
                ->connectTimeout(5)
                ->get(self::ENDPOINT, [
                    'location.latitude' => $coordinates->lat,
                    'location.longitude' => $coordinates->lng,
                    'unitsSystem' => 'METRIC',
                    'languageCode' => $this->language,
                ]);
        } catch (Throwable) {
            Log::warning('Weather lookup failed: connection error.');

            return $empty;
        }

        if ($response->failed()) {
            Log::warning('Weather lookup failed.', ['status' => $response->status()]);

            return $empty;
        }

        $degrees = $response->json('temperature.degrees');
        $zone = $response->json('timeZone.id');

        // Older names ("Asia/Calcutta") are good zones too, but PHP lists them only when asked to. A
        // place without a zone is judged by the clock of whoever is looking.
        $zones = timezone_identifiers_list(DateTimeZone::ALL_WITH_BC);

        return [
            'temperatureC' => is_numeric($degrees) ? round((float) $degrees, 1) : null,
            'condition' => $response->json('weatherCondition.description.text'),
            'timeZone' => is_string($zone) && in_array($zone, $zones, true) ? $zone : null,
        ];
    }
}
