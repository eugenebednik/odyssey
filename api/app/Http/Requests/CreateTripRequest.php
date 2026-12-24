<?php

namespace App\Http\Requests;

class CreateTripRequest extends ApiRequest
{
    /** @return array<string, list<mixed>> */
    public function rules(): array
    {
        return [
            'name' => ['required', 'string', 'min:1', 'max:60'],
            // How far ahead the last day may be, TripService says: it goes by the clock of that zone.
            'lastDay' => ['sometimes', 'nullable', 'string', 'date_format:Y-m-d'],
            'timeZone' => ['required_with:lastDay', 'nullable', 'string', 'timezone:all_with_bc'],
        ];
    }
}
