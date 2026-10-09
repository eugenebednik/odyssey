<?php

namespace App\Http\Requests;

class MemberRouteRequest extends ApiRequest
{
    /** @return array<string, list<mixed>> */
    public function rules(): array
    {
        return [
            // Coordinates travel in the body, never the URL, and are never logged.
            'origin' => ['required', 'array'],
            'origin.lat' => ['required', 'numeric', 'between:-90,90'],
            'origin.lng' => ['required', 'numeric', 'between:-180,180'],
            'mode' => ['required', 'string', 'in:walk,drive'],
            // The member's own clock, as everywhere else: the server has no idea what time it
            // is where they are standing.
            'localTime' => ['required', 'date_format:Y-m-d\TH:i'],
            // Set when someone taps a different stop in the itinerary rather than taking the
            // one the timetable offers.
            'stopIndex' => ['sometimes', 'nullable', 'integer', 'min:0', 'max:24'],
        ];
    }
}
