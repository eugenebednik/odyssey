<?php

namespace App\Http\Requests;

use App\Domain\Coordinates;
use App\Domain\DayAdvice;

class DayPlanRequest extends ApiRequest
{
    /** @return array<string, list<mixed>> */
    public function rules(): array
    {
        $time = ['required', 'string', 'regex:/^([01]\d|2[0-4]):[0-5]\d$/'];

        return [
            ...self::coordinateRules('origin.'),
            'origin.label' => ['sometimes', 'nullable', 'string', 'max:120'],
            'localTime' => self::localTimeRules(),
            'mode' => ['required', 'string', 'in:walk,drive'],
            // Only affects times written into sentences (warnings, notes); arrive/depart stay HH:mm.
            'timeFormat' => ['sometimes', 'string', 'in:12h,24h'],
            // A day changed by hand: the stops stay in the order given, and one stop is a day too.
            'keepOrder' => ['sometimes', 'boolean'],
            'stops' => ['required', 'array', $this->keepsOrder() ? 'min:1' : 'min:2', 'max:8'],
            'stops.*.id' => ['required', 'string', 'max:300', 'distinct'],
            'stops.*.name' => ['required', 'string', 'max:160'],
            'stops.*.kind' => ['sometimes', 'nullable', 'string', 'max:80'],
            'stops.*.tryThis' => ['sometimes', 'array', 'max:3'],
            'stops.*.tryThis.*.name' => ['required', 'string', 'max:80'],
            'stops.*.tryThis.*.source' => ['required', 'string', 'in:reviews,well_known'],
            'stops.*.knownFor' => ['sometimes', 'nullable', 'string', 'max:160'],
            'stops.*.address' => ['sometimes', 'nullable', 'string', 'max:240'],
            'stops.*.lat' => ['required', 'numeric', 'between:-90,90'],
            'stops.*.lng' => ['required', 'numeric', 'between:-180,180'],
            // The stay the person chose. Left out, the advice decides.
            'stops.*.dwellMinutes' => ['sometimes', 'nullable', 'integer', 'between:'.DayAdvice::MIN_DWELL.',480'],
            // The same `hours` object the search returned; only these parts are used.
            'stops.*.hours.alwaysOpen' => ['sometimes', 'boolean'],
            'stops.*.hours.status' => ['sometimes', 'string', 'in:open,closing_soon,closed,unknown'],
            'stops.*.hours.today' => ['sometimes', 'array', 'max:6'],
            'stops.*.hours.today.*.open' => $time,
            'stops.*.hours.today.*.close' => $time,
        ];
    }

    public function keepsOrder(): bool
    {
        return $this->boolean('keepOrder');
    }

    /** @return list<array{id: string, name: string, kind: ?string, address: ?string, location: Coordinates, windows: list<array{int, int}>|null, dwell: ?int}> */
    public function stops(): array
    {
        return array_map(function (array $stop): array {
            $hours = $stop['hours'] ?? [];
            // Up to December 2026 a place that never shuts was "always open" on the holiday it does, too.
            $shut = ($hours['status'] ?? null) === 'closed' && ($hours['today'] ?? null) === [];
            $unknown = ! $shut && (($hours['alwaysOpen'] ?? false) || ($hours['status'] ?? 'unknown') === 'unknown' || ! isset($hours['today']));
            $windows = $unknown ? null : array_map(function (array $window): array {
                $open = self::minutes($window['open']);
                $close = self::minutes($window['close']);

                return [$open, $close <= $open ? $close + 1440 : $close]; // closes after midnight
            }, array_values($hours['today']));

            return [
                'id' => (string) $stop['id'],
                'name' => trim((string) $stop['name']),
                'kind' => isset($stop['kind']) ? trim((string) $stop['kind']) : null,
                'tryThis' => array_map(
                    fn (array $item) => ['name' => trim((string) $item['name']), 'source' => (string) $item['source']],
                    array_values((array) ($stop['tryThis'] ?? [])),
                ),
                'knownFor' => isset($stop['knownFor']) && trim((string) $stop['knownFor']) !== '' ? trim((string) $stop['knownFor']) : null,
                'address' => isset($stop['address']) && trim((string) $stop['address']) !== '' ? trim((string) $stop['address']) : null,
                'location' => new Coordinates((float) $stop['lat'], (float) $stop['lng']),
                // Open all day, as a place that never shuts from Monday to Friday is on a Tuesday:
                // it does not close at midnight, so there is no closing time to plan around.
                'windows' => $windows === [[0, 1440]] ? null : $windows,
                'dwell' => isset($stop['dwellMinutes']) ? (int) $stop['dwellMinutes'] : null,
            ];
        }, array_values((array) $this->input('stops')));
    }

    public function label(): ?string
    {
        $label = $this->input('origin.label');

        return is_string($label) && trim($label) !== '' ? trim($label) : null;
    }

    private static function minutes(string $clock): int
    {
        return (int) substr($clock, 0, 2) * 60 + (int) substr($clock, 3, 2);
    }
}
