<?php

namespace App\Http\Requests;

class SharePlanRequest extends ApiRequest
{
    /** @return array<string, list<mixed>> */
    public function rules(): array
    {
        return [
            'title' => ['required', 'string', 'min:1', 'max:80'],
            // The plan as the client holds it, bounded the same way a saved plan is:
            // LimitPayloadSize caps the request and the stop count is capped here, so one
            // member cannot hang something absurd off a trip everyone else has to load.
            'plan' => ['required', 'array'],
            'plan.stops' => ['required', 'array', 'min:1', 'max:25'],
            'plan.stops.*.name' => ['required', 'string', 'max:120'],
            'plan.stops.*.lat' => ['required', 'numeric', 'between:-90,90'],
            'plan.stops.*.lng' => ['required', 'numeric', 'between:-180,180'],
            // Kept because a member arriving late needs to know which stop the group is at
            // *now*, not merely where the stops are. Optional: a plan can be shared without a
            // timetable, and then the first stop is the best answer anyone has.
            'plan.stops.*.arrive' => ['sometimes', 'nullable', 'string', 'date_format:H:i'],
            'plan.stops.*.depart' => ['sometimes', 'nullable', 'string', 'date_format:H:i'],
        ];
    }
}
