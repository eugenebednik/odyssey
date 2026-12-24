<?php

namespace App\Http\Requests;

class CreateSharedPlanRequest extends ApiRequest
{
    /** @return array<string, list<mixed>> */
    public function rules(): array
    {
        return [
            'title' => ['required', 'string', 'min:1', 'max:80'],
            'plan' => ['required', 'array'],
            'plan.date' => ['sometimes', 'nullable', 'date_format:Y-m-d'],
            // Not kept, see SharedPlanService: it only says whether the first stop is on the next morning.
            'plan.startTime' => ['sometimes', 'nullable', 'string', 'date_format:H:i'],
            'plan.mode' => ['sometimes', 'nullable', 'string', 'in:walk,drive'],
            // The same bounds a trip's plan has: one person cannot make something absurd that
            // everyone opening the link then has to load.
            'plan.stops' => ['required', 'array', 'min:1', 'max:25'],
            'plan.stops.*.name' => ['required', 'string', 'max:120'],
            'plan.stops.*.kind' => ['sometimes', 'nullable', 'string', 'max:80'],
            'plan.stops.*.lat' => ['required', 'numeric', 'between:-90,90'],
            'plan.stops.*.lng' => ['required', 'numeric', 'between:-180,180'],
            'plan.stops.*.arrive' => ['sometimes', 'nullable', 'string', 'date_format:H:i'],
            'plan.stops.*.depart' => ['sometimes', 'nullable', 'string', 'date_format:H:i'],
        ];
    }
}
