<?php

namespace App\Exceptions;

use RuntimeException;

/** An error that is safe to show to API clients verbatim. */
class ApiException extends RuntimeException
{
    /** @param array<string, string> $headers */
    public function __construct(
        public readonly int $status,
        public readonly string $errorCode,
        string $message,
        public readonly array $headers = [],
    ) {
        parent::__construct($message);
    }
}
