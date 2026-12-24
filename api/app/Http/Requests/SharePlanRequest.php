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
            // The day the timetable is for, and the zone its clock times are in: together they say
            // when a stop is over, whatever the phone of the member who asks is set to. Older
            // names ("Asia/Calcutta") are what Google calls some zones, so they are good too.
            'plan.date' => ['sometimes', 'nullable', 'date_format:Y-m-d'],
            'plan.timeZone' => ['sometimes', 'nullable', 'string', 'timezone:all_with_bc'],
            // When the day sets off. A time, not a place: a day that starts shortly before midnight
            // has its first stop on the next morning, and only this says so.
            'plan.startTime' => ['sometimes', 'nullable', 'string', 'date_format:H:i'],
            'plan.mode' => ['sometimes', 'nullable', 'string', 'in:walk,drive'],
            'plan.stops' => ['required', 'array', 'min:1', 'max:25'],
            'plan.stops.*.name' => ['required', 'string', 'max:120'],
            'plan.stops.*.kind' => ['sometimes', 'nullable', 'string', 'max:80'],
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
