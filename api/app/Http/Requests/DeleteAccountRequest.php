<?php

namespace App\Http\Requests;

class DeleteAccountRequest extends ApiRequest
{
    /** @return array<string, list<mixed>> */
    public function rules(): array
    {
        // Nothing is asked of the single passes: one that is not even a string is no better than an
        // expired one, and neither may stand in the way of the deletion.
        return ['tripTokens' => ['sometimes', 'nullable', 'array', 'max:50']];
    }
}
