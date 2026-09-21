<?php

namespace App\Http\Requests;

use App\Domain\Coordinates;

class TravelTimesRequest extends ApiRequest
{
    /** @return array<string, list<mixed>> */
    public function rules(): array
    {
        return [
            ...self::coordinateRules('origin.'),
            'mode' => ['required', 'string', 'in:walk,drive'],
            'destinations' => ['required', 'array', 'min:1', 'max:25'],
            'destinations.*.id' => ['required', 'string', 'max:300', 'distinct'],
            'destinations.*.lat' => ['required', 'numeric', 'between:-90,90'],
            'destinations.*.lng' => ['required', 'numeric', 'between:-180,180'],
        ];
    }

    /** @return array<string, Coordinates> */
    public function destinations(): array
    {
        $destinations = [];
        foreach ((array) $this->input('destinations') as $destination) {
            $destinations[(string) $destination['id']] = new Coordinates((float) $destination['lat'], (float) $destination['lng']);
        }

        return $destinations;
    }
}
