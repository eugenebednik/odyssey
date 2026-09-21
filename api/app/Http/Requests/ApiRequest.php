<?php

namespace App\Http\Requests;

use App\Domain\Coordinates;
use App\Domain\LocalDateTime;
use Closure;
use Illuminate\Foundation\Http\FormRequest;

abstract class ApiRequest extends FormRequest
{
    public function authorize(): bool
    {
        return true;
    }

    /** @return array<string, list<mixed>> */
    protected static function coordinateRules(string $prefix = ''): array
    {
        return [
            $prefix.'lat' => ['required', 'numeric', 'between:-90,90'],
            $prefix.'lng' => ['required', 'numeric', 'between:-180,180'],
        ];
    }

    /** @return list<mixed> */
    protected static function localTimeRules(): array
    {
        return ['required', 'string', function (string $attribute, mixed $value, Closure $fail): void {
            if (! is_string($value) || ! LocalDateTime::isValid($value)) {
                $fail('The :attribute must be a real local date and time formatted as YYYY-MM-DDTHH:mm.');
            }
        }];
    }

    public function coordinates(string $prefix = ''): Coordinates
    {
        return new Coordinates((float) $this->input($prefix.'lat'), (float) $this->input($prefix.'lng'));
    }

    public function localTime(): LocalDateTime
    {
        return LocalDateTime::parse((string) $this->input('localTime'));
    }
}
