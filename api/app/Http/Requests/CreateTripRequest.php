<?php

namespace App\Http\Requests;

class CreateTripRequest extends ApiRequest
{
    /** @return array<string, list<mixed>> */
    public function rules(): array
    {
        return ['name' => ['required', 'string', 'min:1', 'max:60']];
    }
}
