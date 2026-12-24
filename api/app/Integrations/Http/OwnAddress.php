<?php

namespace App\Integrations\Http;

use Illuminate\Http\Client\Factory as Http;
use Illuminate\Support\Facades\Log;
use Throwable;

/**
 * This API, asked from outside by itself. A machine without visitors is put to sleep after a few minutes,
 * and a request that comes in by its public address is what counts as a visitor. See `trips:watch`.
 */
class OwnAddress
{
    public function __construct(private readonly Http $http, private readonly string $address) {}

    /** It stays awake a while longer. Without an address there is nobody who would put it to sleep. */
    public function stayAwake(): void
    {
        if ($this->address === '') {
            return;
        }

        try {
            $this->http->timeout(10)->connectTimeout(5)->get($this->address.'/healthz');
        } catch (Throwable) {
            Log::warning('The API could not reach its own address to stay awake.');
        }
    }
}
