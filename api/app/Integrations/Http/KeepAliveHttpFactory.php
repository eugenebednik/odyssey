<?php

namespace App\Integrations\Http;

use Illuminate\Contracts\Events\Dispatcher;
use Illuminate\Http\Client\Factory;
use Illuminate\Http\Client\PendingRequest;

/**
 * Laravel's HTTP client, with every request sent through the worker's kept connections
 * (see OutboundConnections). Nothing else about the client changes: Http::fake() and the
 * stubs in the tests answer before the handler is reached.
 */
final class KeepAliveHttpFactory extends Factory
{
    public function __construct(private readonly OutboundConnections $connections, ?Dispatcher $dispatcher = null)
    {
        parent::__construct($dispatcher);
    }

    protected function newPendingRequest()
    {
        return parent::newPendingRequest()->setHandler($this->connections);
    }

    /**
     * Http::pool() and Http::batch() make a handler of their own for every pool and ask the
     * factory for requests on it, which would open new connections for every venue search.
     * They get requests on the kept handler instead; it serves concurrent requests as well.
     *
     * @param  callable  $handler  the pool's own handler, not used
     */
    public function setHandler($handler): PendingRequest
    {
        return $this->createPendingRequest();
    }
}
