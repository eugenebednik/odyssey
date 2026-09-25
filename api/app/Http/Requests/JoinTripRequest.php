<?php

namespace App\Http\Requests;

class JoinTripRequest extends ApiRequest
{
    /** @return array<string, list<mixed>> */
    public function rules(): array
    {
        // Whatever the person wants the rest of the group to call them. Not an identity, and
        // never checked against anything — it is a label on a pin.
        return ['displayName' => ['required', 'string', 'min:1', 'max:40']];
    }
}
