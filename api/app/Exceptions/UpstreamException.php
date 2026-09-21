<?php

namespace App\Exceptions;

use RuntimeException;
use Throwable;

/**
 * A third-party dependency (Google, Gemini) failed. The message is for logs
 * only — it must never contain request URLs, since Google keys travel in them.
 */
class UpstreamException extends RuntimeException
{
    public function __construct(public readonly string $service, string $message, ?Throwable $previous = null)
    {
        parent::__construct("[$service] $message", 0, $previous);
    }
}
