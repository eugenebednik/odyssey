<?php

namespace App\Http\Requests;

class SignInRequest extends ApiRequest
{
    /** @return array<string, list<mixed>> */
    public function rules(): array
    {
        return [
            'provider' => ['required', 'string', 'in:apple,google'],
            // The identity token from Apple or Google. Its signature is checked before any of
            // it is believed, so length is the only thing worth asserting here.
            'idToken' => ['required', 'string', 'max:8192'],
            // Apple hands the client a name on the very first sign-in and never again, so the
            // client may pass it along. It is used only when the token carries no name.
            'name' => ['sometimes', 'nullable', 'string', 'max:40'],
        ];
    }
}
