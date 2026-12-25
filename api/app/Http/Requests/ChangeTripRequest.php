<?php

namespace App\Http\Requests;

class ChangeTripRequest extends ApiRequest
{
    /** @return array<string, list<mixed>> */
    public function rules(): array
    {
        // Whether the date is near enough, and which clock counts, only the trip can say: see TripService.
        return [
            'lastDay' => ['required_without:inviteOpen', 'string', 'date_format:Y-m-d'],
            'timeZone' => ['sometimes', 'nullable', 'string', 'timezone:all_with_bc'],
            'inviteOpen' => ['sometimes', 'boolean'],
        ];
    }
}
