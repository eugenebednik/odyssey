<?php

use App\Exceptions\ApiExceptionRenderer;
use App\Http\Middleware\ForceJson;
use App\Http\Middleware\LimitPayloadSize;
use App\Http\Middleware\PruneExpiredTrips;
use App\Http\Middleware\SecurityHeaders;
use Illuminate\Foundation\Application;
use Illuminate\Foundation\Configuration\Exceptions;
use Illuminate\Foundation\Configuration\Middleware;
use Illuminate\Http\Request;
use Illuminate\Support\Facades\Log;

return Application::configure(basePath: dirname(__DIR__))
    ->withRouting(
        api: __DIR__.'/../routes/api.php',
        commands: __DIR__.'/../routes/console.php',
        apiPrefix: '',
    )
    ->withMiddleware(function (Middleware $middleware): void {
        // Trusted proxies are configured in AppServiceProvider (needs config()).
        $middleware->api(prepend: [
            ForceJson::class,
            LimitPayloadSize::class,
        ], append: [
            SecurityHeaders::class,
            // Terminable: clears up trips that are over after the response, at most once a minute.
            PruneExpiredTrips::class,
        ]);
    })
    ->withExceptions(function (Exceptions $exceptions): void {
        $exceptions->shouldRenderJsonWhen(fn (Request $request) => true);

        // A failed query says what it was about to write: somebody's exact position, a name, an
        // email address. So neither its message nor its trace is logged, only what helps to find it.
        $exceptions->report(function (Throwable $e): ?false {
            for ($cause = $e; $cause !== null && ! $cause instanceof PDOException; $cause = $cause->getPrevious());

            if ($cause === null) {
                return null;
            }

            Log::error('A database query failed.', [
                'error' => $e::class,
                'sqlstate' => $cause->getCode(),
                'route' => request()->route()?->uri(),
                'at' => basename($e->getFile()).':'.$e->getLine(),
            ]);

            return false;
        });

        $exceptions->render(fn (Throwable $e, Request $request) => ApiExceptionRenderer::render($e, $request));
    })->create();
