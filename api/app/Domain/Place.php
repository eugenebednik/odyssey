<?php

namespace App\Domain;

/**
 * A venue as reported by the places provider — facts only, no LLM text.
 *
 * Periods use the Google Places (New) shape:
 *   ['open' => ['day' => 0-6, 'hour' => h, 'minute' => m, 'date' => ['year','month','day']?], 'close' => …?]
 * A period without 'close' means open around the clock.
 */
final readonly class Place
{
    /**
     * @param  list<string>  $types
     * @param  list<string>  $reviews  short excerpts of recent reviews
     * @param  list<array<string, mixed>>|null  $regularPeriods  null = hours unknown
     * @param  list<array<string, mixed>>|null  $currentPeriods  dated periods for the coming week (holidays applied)
     */
    public function __construct(
        public string $id,
        public string $name,
        public Coordinates $location,
        public ?string $kind = null,
        public array $types = [],
        public ?string $address = null,
        public ?float $rating = null,
        public ?int $ratingCount = null,
        public ?int $priceLevel = null,
        public ?array $regularPeriods = null,
        public ?array $currentPeriods = null,
        public ?string $editorialSummary = null,
        public ?string $googleMapsUrl = null,
        public ?string $websiteUrl = null,
        // Visitor-written text. Used once to brief the LLM and deliberately NOT part of
        // toArray(): review text is never cached or stored.
        public array $reviews = [],
        public ?string $reviewSummary = null,
    ) {}

    /** @param array<string, mixed> $data */
    public static function fromArray(array $data): self
    {
        return new self(
            id: $data['id'],
            name: $data['name'],
            location: new Coordinates($data['location']['lat'], $data['location']['lng']),
            kind: $data['kind'] ?? null,
            types: $data['types'] ?? [],
            address: $data['address'] ?? null,
            rating: $data['rating'] ?? null,
            ratingCount: $data['ratingCount'] ?? null,
            priceLevel: $data['priceLevel'] ?? null,
            regularPeriods: $data['regularPeriods'] ?? null,
            currentPeriods: $data['currentPeriods'] ?? null,
            editorialSummary: $data['editorialSummary'] ?? null,
            googleMapsUrl: $data['googleMapsUrl'] ?? null,
            websiteUrl: $data['websiteUrl'] ?? null,
        );
    }

    /** @return array<string, mixed> */
    public function toArray(): array
    {
        return [
            'id' => $this->id,
            'name' => $this->name,
            'location' => $this->location->toArray(),
            'kind' => $this->kind,
            'types' => $this->types,
            'address' => $this->address,
            'rating' => $this->rating,
            'ratingCount' => $this->ratingCount,
            'priceLevel' => $this->priceLevel,
            'regularPeriods' => $this->regularPeriods,
            'currentPeriods' => $this->currentPeriods,
            'editorialSummary' => $this->editorialSummary,
            'googleMapsUrl' => $this->googleMapsUrl,
            'websiteUrl' => $this->websiteUrl,
        ];
    }

    /** Popularity-weighted quality, used when the LLM is unavailable. */
    public function popularityScore(): float
    {
        return ($this->rating ?? 3.5) * log(2 + ($this->ratingCount ?? 0));
    }
}
