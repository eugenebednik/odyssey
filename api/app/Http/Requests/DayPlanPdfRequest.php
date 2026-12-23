<?php

namespace App\Http\Requests;

class DayPlanPdfRequest extends ApiRequest
{
    /** @return array<string, list<mixed>> */
    public function rules(): array
    {
        $clock = ['required', 'string', 'regex:/^([01]\d|2[0-3]):[0-5]\d$/'];
        $minutes = ['required', 'integer', 'between:0,10000'];

        return [
            'units' => ['required', 'string', 'in:metric,imperial'],
            'timeFormat' => ['sometimes', 'string', 'in:12h,24h'],
            'locationLabel' => ['sometimes', 'nullable', 'string', 'max:120'],
            // Null for a day changed by hand.
            'plan.headline' => ['sometimes', 'nullable', 'string', 'max:300'],
            'plan.mode' => ['required', 'string', 'in:walk,drive'],
            'plan.date' => ['required', 'date_format:Y-m-d'],
            'plan.startTime' => $clock,
            'plan.endTime' => $clock,
            'plan.totalMinutes' => $minutes,
            'plan.travelMinutes' => $minutes,
            'plan.visitMinutes' => $minutes,
            'plan.distanceMeters' => ['required', 'integer', 'between:0,5000000'],
            'plan.stops' => ['required', 'array', 'min:1', 'max:8'],
            'plan.stops.*.order' => ['required', 'integer', 'between:1,8'],
            'plan.stops.*.name' => ['required', 'string', 'max:160'],
            'plan.stops.*.id' => ['sometimes', 'nullable', 'string', 'max:300'],
            'plan.stops.*.kind' => ['sometimes', 'nullable', 'string', 'max:80'],
            'plan.stops.*.tryThis' => ['sometimes', 'array', 'max:3'],
            'plan.stops.*.tryThis.*.name' => ['required', 'string', 'max:80'],
            'plan.stops.*.tryThis.*.source' => ['required', 'string', 'in:reviews,well_known'],
            'plan.stops.*.knownFor' => ['sometimes', 'nullable', 'string', 'max:160'],
            'plan.stops.*.address' => ['sometimes', 'nullable', 'string', 'max:240'],
            'plan.stops.*.location.lat' => ['sometimes', 'numeric', 'between:-90,90'],
            'plan.stops.*.location.lng' => ['sometimes', 'numeric', 'between:-180,180'],
            'plan.stops.*.arrive' => $clock,
            'plan.stops.*.depart' => $clock,
            'plan.stops.*.travelMinutes' => $minutes,
            'plan.stops.*.distanceMeters' => ['required', 'integer', 'between:0,5000000'],
            'plan.stops.*.dwellMinutes' => $minutes,
            'plan.stops.*.note' => ['sometimes', 'nullable', 'string', 'max:240'],
            'plan.stops.*.warning' => ['sometimes', 'nullable', 'string', 'max:240'],
            'plan.returnLeg.travelMinutes' => $minutes,
            'plan.returnLeg.distanceMeters' => ['required', 'integer', 'between:0,5000000'],
            'plan.returnLeg.arrive' => $clock,
        ];
    }
}
