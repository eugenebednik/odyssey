<?php

namespace App\Http\Requests;

class CreateSessionRequest extends ApiRequest
{
    /** @return array<string, list<mixed>> */
    public function rules(): array
    {
        return ['client' => ['required', 'string', 'in:web,ios,android']];
    }
}
