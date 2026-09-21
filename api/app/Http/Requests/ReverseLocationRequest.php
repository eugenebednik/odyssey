<?php

namespace App\Http\Requests;

class ReverseLocationRequest extends ApiRequest
{
    /** @return array<string, list<mixed>> */
    public function rules(): array
    {
        return self::coordinateRules();
    }
}
