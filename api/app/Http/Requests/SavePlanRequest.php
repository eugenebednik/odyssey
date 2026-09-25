<?php

namespace App\Http\Requests;

class SavePlanRequest extends ApiRequest
{
    /** @return array<string, list<mixed>> */
    public function rules(): array
    {
        return [
            'title' => ['required', 'string', 'min:1', 'max:80'],
            // The plan as the client holds it. LimitPayloadSize already caps the request, and
            // the stop count is bounded here so one account cannot store something absurd.
            'plan' => ['required', 'array'],
            'plan.stops' => ['required', 'array', 'min:1', 'max:25'],
            'plan.stops.*.name' => ['required', 'string', 'max:120'],
            'plan.stops.*.lat' => ['required', 'numeric', 'between:-90,90'],
            'plan.stops.*.lng' => ['required', 'numeric', 'between:-180,180'],
        ];
    }
}
