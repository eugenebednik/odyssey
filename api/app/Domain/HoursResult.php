<?php

namespace App\Domain;

final readonly class HoursResult
{
    public const OPEN = 'open';

    public const CLOSING_SOON = 'closing_soon';

    public const CLOSED = 'closed';

    public const UNKNOWN = 'unknown';

    /** @param list<array{open: string, close: string}> $today */
    public function __construct(
        public string $status,
        public string $statusText,
        public bool $alwaysOpen,
        public array $today,
    ) {}

    public function isOpen(): bool
    {
        return $this->status === self::OPEN || $this->status === self::CLOSING_SOON;
    }

    /** Sort weight: open first, then unknown, then closed. */
    public function rank(): int
    {
        return match ($this->status) {
            self::OPEN => 0,
            self::CLOSING_SOON => 1,
            self::UNKNOWN => 2,
            default => 3,
        };
    }

    /** @return array<string, mixed> */
    public function toArray(): array
    {
        return [
            'status' => $this->status,
            'statusText' => $this->statusText,
            'alwaysOpen' => $this->alwaysOpen,
            'today' => $this->today,
        ];
    }
}
