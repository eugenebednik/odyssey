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
            // The clock of the device that asks. It decides only for a plan that does not say
            // which zone it is in: see TripRouteService.
            'localTime' => ['required', 'date_format:Y-m-d\TH:i'],
            // Set when someone taps a different stop in the itinerary rather than taking the
            // one the timetable offers.
            'stopIndex' => ['sometimes', 'nullable', 'integer', 'min:0', 'max:24'],
        ];
    }
}
