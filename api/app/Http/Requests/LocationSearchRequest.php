<?php

namespace App\Http\Requests;

class LocationSearchRequest extends ApiRequest
{
    /** @return array<string, list<mixed>> */
    public function rules(): array
    {
        return ['query' => ['required', 'string', 'min:2', 'max:120']];
    }
}
