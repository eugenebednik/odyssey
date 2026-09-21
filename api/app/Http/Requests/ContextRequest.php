<?php

namespace App\Http\Requests;

class ContextRequest extends ApiRequest
{
    /** @return array<string, list<mixed>> */
    public function rules(): array
    {
        return [
            ...self::coordinateRules('location.'),
            'localTime' => self::localTimeRules(),
        ];
    }
}
