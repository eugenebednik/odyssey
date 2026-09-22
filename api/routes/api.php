<?php

use App\Http\Controllers\ContextController;
use App\Http\Controllers\DayPlanController;
use App\Http\Controllers\LegalController;
use App\Http\Controllers\LocationController;
use App\Http\Controllers\SessionController;
use App\Http\Controllers\TravelTimesController;
use App\Http\Controllers\VenueSearchController;
use App\Http\Middleware\AuthenticateSession;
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
    });
});
