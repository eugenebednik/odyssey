<?php

use App\Integrations\Http\OutboundConnections;
use App\Services\AccountService;
use App\Services\DayPlanService;
use App\Services\LocationService;
use App\Services\TokenService;
use App\Services\TripService;
use App\Services\VenueSearchService;
use Laravel\Octane\Octane;

/*
 * The API runs under Laravel Octane: a worker boots the application once and answers hundreds
 * of requests with it. Under php-fpm every request started from nothing, so a value kept in a
 * static property was gone by the next one. Now it is still there, and one visitor's data can
 * show up in another visitor's answer.
 *
 * These tests do not prove the code is safe. They stop the two ways state most often starts
 * to outlive a request, so that doing either takes a deliberate edit here and a review.
 */

/** @return list<string> "path:line: code" for every match in app/ */
function linesInApp(string $pattern): array
{
    $found = [];
    $files = new RecursiveIteratorIterator(new RecursiveDirectoryIterator(app_path(), FilesystemIterator::SKIP_DOTS));

    foreach ($files as $file) {
        if ($file->getExtension() !== 'php') {
            continue;
        }

        foreach (file($file->getPathname()) ?: [] as $number => $line) {
            if (preg_match($pattern, $line) === 1) {
                $found[] = str_replace(base_path().'/', '', $file->getPathname()).':'.($number + 1).': '.trim($line);
            }
        }
    }

    return $found;
}

it('keeps nothing in static properties, static variables or once()', function () {
    // `static function` and `static fn` are fine: they hold no value.
    $static = linesInApp('/^\s*(?:(?:public|protected|private|readonly|final)\s+)*static\s+(?!function\b|fn\b)[?\\\\\w|]*\s*\$/');
    $once = linesInApp('/(?<![\w>:$])once\s*\(/');

    expect([...$static, ...$once])->toBe([], 'A static value or once() lives as long as the Octane worker, across requests. '
        .'Keep per-request values on an object the container builds per request, or cache them in the cache store.');
});

it('boots no service of its own ahead of the requests except the kept connections', function () {
    // A service on the "warm" list is built once per worker and shared by every request. The
    // only one of ours is the object that holds the HTTPS connections, which is the point of
    // it; it carries no headers, tokens or cookies. Anything added here needs the same review.
    expect(config('octane.warm'))->toBe([...Octane::defaultServicesToWarm(), OutboundConnections::class]);
});

it('builds every other service again for each request', function () {
    // Octane hands each request a copy of the application: a singleton that is first asked for
    // during a request lives in that copy and goes with it. That holds only while no provider
    // or boot code asks for the service earlier, which this checks for the ones that see user
    // data or credentials.
    foreach ([
        TokenService::class,
        TripService::class,
        AccountService::class,
        VenueSearchService::class,
        LocationService::class,
        DayPlanService::class,
    ] as $service) {
        expect(app()->resolved($service))->toBeFalse("{$service} was built while the application booted, so one instance would serve every request.");
    }
});
