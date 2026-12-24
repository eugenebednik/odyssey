<?php

namespace App\Http\Requests;

use App\Domain\Coordinates;
use App\Domain\Radius;
use Illuminate\Validation\Validator;

class VenueSearchRequest extends ApiRequest
{
    /** @return array<string, list<mixed>> */
    public function rules(): array
    {
        return [
            ...self::coordinateRules('location.'),
            'location.label' => ['sometimes', 'nullable', 'string', 'max:120'],
            // Where the traveller actually is, when they moved the search area elsewhere.
            'origin' => ['sometimes', 'array'],
            'origin.lat' => ['required_with:origin', 'numeric', 'between:-90,90'],
            'origin.lng' => ['required_with:origin', 'numeric', 'between:-180,180'],
            'localTime' => self::localTimeRules(),
            'radius.value' => ['required', 'numeric', 'gt:0'],
            'radius.unit' => ['required', 'string', 'in:km,mi'],
            'query' => ['required', 'string', 'min:1', 'max:200'],
            'limit' => ['sometimes', 'integer', 'between:1,20'],
            // Only affects times written into sentences (summary, blurb); hours stay HH:mm.
            'timeFormat' => ['sometimes', 'string', 'in:12h,24h'],
        ];
    }

    /** @return list<callable(Validator): void> */
    public function after(): array
    {
        return [function (Validator $validator): void {
            if ($validator->errors()->hasAny(['radius.value', 'radius.unit'])) {
                return;
            }

            $meters = $this->radius()->meters();
            $min = (int) config('odyssey.search.min_radius_meters');
            $max = (int) config('odyssey.search.max_radius_meters');

            if ($meters < $min || $meters > $max) {
                $validator->errors()->add('radius.value', sprintf(
                    'The radius must be between %d m and %d km (100 mi).', $min, intdiv($max, 1000),
                ));
            }
        }];
    }

    public function radius(): Radius
    {
        return new Radius((float) $this->input('radius.value'), (string) $this->input('radius.unit'));
    }

    /** The traveller's own position; defaults to the search centre. */
    public function origin(): Coordinates
    {
        return $this->has('origin') ? $this->coordinates('origin.') : $this->coordinates('location.');
    }

    public function label(): ?string
    {
        $label = $this->input('location.label');

        return is_string($label) && trim($label) !== '' ? trim($label) : null;
    }
}
