<?php

use App\Http\Controllers\AuthController;
use App\Http\Controllers\ContextController;
use App\Http\Controllers\DayPlanController;
use App\Http\Controllers\LegalController;
use App\Http\Controllers\LocationController;
use App\Http\Controllers\SavedPlanController;
use App\Http\Controllers\SessionController;
use App\Http\Controllers\SharedPlanController;
use App\Http\Controllers\TravelTimesController;
use App\Http\Controllers\TripController;
use App\Http\Controllers\TripMemberController;
use App\Http\Controllers\TripModerationController;
use App\Http\Controllers\VenueSearchController;
use App\Http\Middleware\AuthenticateSession;
use App\Http\Middleware\RequireAccount;
use App\Http\Middleware\ResolveTripMember;
use Illuminate\Support\Facades\Route;

Route::get('/healthz', fn () => response()->json(['status' => 'ok']));

Route::prefix('v1')->middleware('throttle:global')->group(function (): void {
    Route::post('/session', [SessionController::class, 'store'])->middleware('throttle:session');
    Route::get('/legal', LegalController::class);

    Route::middleware(AuthenticateSession::class)->group(function (): void {
        Route::post('/locations/search', [LocationController::class, 'search']);
        Route::post('/locations/reverse', [LocationController::class, 'reverse']);
        Route::post('/context', ContextController::class);
        Route::post('/travel-times', TravelTimesController::class);
        Route::post('/plans', [DayPlanController::class, 'store'])->middleware('throttle:search');
        Route::post('/plans/pdf', [DayPlanController::class, 'pdf']);
        Route::post('/venues/search', VenueSearchController::class)->middleware('throttle:search');

        // A plan sent as a link. No account: pressing Share is the request to keep it, and
        // it is the one thing above the sign-in line that stores anything (for 30 days).
        Route::post('/plans/shared', [SharedPlanController::class, 'store'])->middleware('throttle:search');
        Route::get('/plans/shared/{id}', [SharedPlanController::class, 'show']);

        // Signing in. Everything above this line works without an account and stores nothing.
        Route::post('/auth/sign-in', [AuthController::class, 'store'])->middleware('throttle:session');

        Route::middleware(RequireAccount::class)->group(function (): void {
            Route::get('/me', [AuthController::class, 'show']);
            Route::delete('/me', [AuthController::class, 'destroy']);
            Route::post('/trips', [TripController::class, 'store']);
            Route::get('/trips', [TripController::class, 'index']);
            // Days kept in an account: no client offers it, and nothing new is taken (410). What is
            // there can still be read and deleted.
            Route::post('/plans/saved', [SavedPlanController::class, 'store']);
            Route::get('/plans/saved', [SavedPlanController::class, 'index']);
            Route::delete('/plans/saved/{plan}', [SavedPlanController::class, 'destroy']);
        });

        // Joining needs the link, not an account. The trip pass returned here is what proves
        // membership on the routes below.
        Route::post('/trips/{code}/join', [TripMemberController::class, 'join']);

        // Asked by whoever opens an invite, before they join. The trip limiter counts a caller
        // without a pass by address, so codes cannot be tried faster here than anywhere else.
        Route::get('/trips/{code}/open', [TripMemberController::class, 'open'])
            ->middleware('throttle:trip')
            ->withoutMiddleware('throttle:global');

        // Reading the map and sending a position are limited per member, not per IP, so that a
        // group on one hotel wifi is not throttled for travelling together. Joining stays under
        // the IP limit: minting passes is the part worth rationing by address.
        Route::middleware([ResolveTripMember::class, 'throttle:trip'])
            ->withoutMiddleware('throttle:global')
            ->group(function (): void {
                Route::get('/trips/{code}', [TripController::class, 'show']);
                Route::patch('/trips/{code}', [TripController::class, 'update']);
                Route::put('/trips/{code}/plan', [TripController::class, 'sharePlan']);
                Route::delete('/trips/{code}/plan', [TripController::class, 'unsharePlan']);
                Route::delete('/trips/{code}', [TripController::class, 'destroy']);
                Route::put('/trips/{code}/me/position', [TripMemberController::class, 'position']);
                Route::post('/trips/{code}/me/route', [TripMemberController::class, 'route'])->middleware('throttle:trip_route');
                Route::delete('/trips/{code}/me/position', [TripMemberController::class, 'stopSharing']);
                Route::delete('/trips/{code}/me', [TripMemberController::class, 'leave']);

                // Reporting to the organizer, blocking for oneself, and removing.
                Route::post('/trips/{code}/plan/reports', [TripModerationController::class, 'reportDay']);
                Route::delete('/trips/{code}/plan/reports', [TripModerationController::class, 'dismissDay']);
                Route::post('/trips/{code}/members/{member}/reports', [TripModerationController::class, 'reportMember'])->whereUuid('member');
                Route::delete('/trips/{code}/members/{member}/reports', [TripModerationController::class, 'dismissMember'])->whereUuid('member');
                Route::put('/trips/{code}/members/{member}/block', [TripModerationController::class, 'block'])->whereUuid('member');
                Route::delete('/trips/{code}/members/{member}/block', [TripModerationController::class, 'unblock'])->whereUuid('member');
                Route::delete('/trips/{code}/members/{member}', [TripModerationController::class, 'remove'])->whereUuid('member');
            });
    });
});
