<?php

namespace App\Integrations\Http;

use Closure;
use GuzzleHttp\Promise\PromiseInterface;
use GuzzleHttp\TransportSharing;
use GuzzleHttp\Utils;
use Psr\Http\Message\RequestInterface;

/**
 * The one Guzzle handler every outbound call goes through, kept from request to request so
 * that a call to Google or to the model provider uses the connection an earlier call opened.
 *
 * Left alone, Laravel's HTTP client builds a new Guzzle client and handler for every call, so
 * every call pays for a TCP and TLS handshake. Under Octane a worker answers hundreds of
 * requests, and this object lives as long as the worker does: it is a singleton resolved when
 * the worker boots (config/octane.php, "warm").
 *
 * Only the transport is shared: sockets, the DNS cache and TLS sessions. Headers, tokens and
 * cookies belong to each call's own Guzzle client and never reach this class.
 *
 * Connections are kept only while the worker is in use. The Fly machine is suspended when
 * nobody calls it, and a connection that sat through a suspension looks open here and is
 * closed at the other end, so anything idle for longer than the limit is closed instead of
 * reused (App\Octane\CloseIdleConnections asks before every request).
 */
final class OutboundConnections
{
    /** @var (callable(RequestInterface, array<array-key, mixed>): PromiseInterface)|null */
    private $handler = null;

    private float $lastUsedWall;

    private int $lastUsedMonotonic;

    /**
     * @param  float  $maxIdleSeconds  how long the worker may sit idle before its connections are closed
     * @param  (Closure(): callable)|null  $makeHandler  builds the Guzzle handler; tests pass their own
     */
    public function __construct(
        private readonly float $maxIdleSeconds = 30.0,
        private readonly ?Closure $makeHandler = null,
    ) {
        $this->touch();
    }

    /**
     * The Guzzle handler itself: send one request on a kept connection where there is one.
     *
     * @param  array<array-key, mixed>  $options
     */
    public function __invoke(RequestInterface $request, array $options): PromiseInterface
    {
        return ($this->handler ??= $this->newHandler())($request, $options);
    }

    /**
     * Called before a request is handled. True when the worker sat idle for longer than the
     * limit: the kept connections have been closed, and the caller closes its own as well.
     *
     * Two clocks, because either can miss a suspension: the wall clock is set forward when the
     * machine wakes but may be late by a few seconds, and the monotonic clock stands still
     * while the machine sleeps, so it shows only the idle time before the suspension.
     */
    public function wokeUpStale(?float $wallNow = null, ?int $monotonicNow = null): bool
    {
        $wallNow ??= microtime(true);
        $monotonicNow ??= hrtime(true);

        $idle = max($wallNow - $this->lastUsedWall, ($monotonicNow - $this->lastUsedMonotonic) / 1e9);
        $this->touch($wallNow, $monotonicNow);

        if ($idle <= $this->maxIdleSeconds) {
            return false;
        }

        $this->close();

        return true;
    }

    /** Called when a request has been answered: the idle time counts from here. */
    public function touch(?float $wallNow = null, ?int $monotonicNow = null): void
    {
        $this->lastUsedWall = $wallNow ?? microtime(true);
        $this->lastUsedMonotonic = $monotonicNow ?? hrtime(true);
    }

    /** Close every kept connection. The next call opens new ones. */
    public function close(): void
    {
        $this->handler = null;
    }

    private function newHandler(): callable
    {
        if ($this->makeHandler !== null) {
            return ($this->makeHandler)();
        }

        // Guzzle's own choice of handler (cURL, for single and for concurrent requests), with
        // the DNS cache and TLS sessions shared between its handles where libcurl can.
        return Utils::chooseHandler(['transport_sharing' => TransportSharing::HANDLER_PREFER]);
    }
}
