<?php

namespace App\Exceptions;

use App\Http\Middleware\SecurityHeaders;
use Illuminate\Http\Exceptions\ThrottleRequestsException;
use Illuminate\Http\JsonResponse;
use Illuminate\Http\Request;
use Illuminate\Validation\ValidationException;
use Symfony\Component\HttpKernel\Exception\HttpExceptionInterface;
use Throwable;

/**
 * Renders every failure as the contract's error envelope and makes sure no
 * internals (traces, upstream messages, keys) reach the client.
 */
class ApiExceptionRenderer
{
    public static function render(Throwable $e, Request $request): JsonResponse
    {
        [$status, $code, $message, $details, $headers] = self::describe($e);

        $error = ['code' => $code, 'message' => $message];
        if ($details !== null) {
            $error['details'] = $details;
        }

        $response = new JsonResponse(['error' => $error], $status, $headers);

        return SecurityHeaders::apply($response, $request->isSecure());
    }

    /** @return array{int, string, string, array<string, mixed>|null, array<string, mixed>} */
    private static function describe(Throwable $e): array
    {
        if ($e instanceof ApiException) {
            return [$e->status, $e->errorCode, $e->getMessage(), null, $e->headers];
        }

        if ($e instanceof ValidationException) {
            return [422, 'validation_failed', 'The given data was invalid.', $e->errors(), []];
        }

        if ($e instanceof ThrottleRequestsException) {
            return [429, 'rate_limited', 'Too many requests. Slow down and retry shortly.', null, $e->getHeaders()];
        }

        if ($e instanceof UpstreamException) {
            return [502, 'upstream_failed', 'A service Odyssey depends on is unavailable. Try again shortly.', null, []];
        }

        if ($e instanceof HttpExceptionInterface) {
            $status = $e->getStatusCode();
            [$code, $message] = match ($status) {
                400 => ['bad_request', 'The request could not be understood.'],
                401 => ['unauthenticated', 'A session token is required.'],
                403 => ['forbidden', 'This action is not allowed.'],
                404 => ['not_found', 'The requested resource does not exist.'],
                405 => ['method_not_allowed', 'This method is not allowed for the requested resource.'],
                413 => ['payload_too_large', 'The request body is too large.'],
                429 => ['rate_limited', 'Too many requests. Slow down and retry shortly.'],
                default => $status >= 500
                    ? ['server_error', 'Something went wrong.']
                    : ['bad_request', 'The request could not be processed.'],
            };

            return [$status, $code, $message, null, $e->getHeaders()];
        }

        return [500, 'server_error', 'Something went wrong.', null, []];
    }
}
