<?php

namespace App\Http\Requests;

class TripPositionRequest extends ApiRequest
{
    /** @return array<string, list<mixed>> */
    public function rules(): array
    {
        return [
            'lat' => ['required', 'numeric', 'between:-90,90'],
            'lng' => ['required', 'numeric', 'between:-180,180'],
            // A phone reporting a kilometre of uncertainty is not worth drawing; the clients
            // decide what to do with it, but an absurd value is rejected outright.
            'accuracyM' => ['sometimes', 'nullable', 'integer', 'between:0,100000'],
        ];
    }
}
