<?php

namespace App\Http\Controllers;

use App\Http\Requests\DayPlanPdfRequest;
use App\Http\Requests\DayPlanRequest;
use App\Services\DayPlanPdf;
use App\Services\DayPlanService;
use Illuminate\Http\JsonResponse;
use Illuminate\Http\Response;

class DayPlanController extends Controller
{
    public function store(DayPlanRequest $request, DayPlanService $plans): JsonResponse
    {
        return response()->json($plans->plan(
            $request->coordinates('origin.'),
            $request->label(),
            $request->localTime(),
            (string) $request->input('mode'),
            $request->stops(),
            (string) $request->input('timeFormat', '24h'),
        ));
    }

    /** Stateless export: the client sends the plan it is showing and gets a styled PDF back. */
    public function pdf(DayPlanPdfRequest $request, DayPlanPdf $pdf): Response
    {
        return response($pdf->render($request->validated()), 200, [
            'Content-Type' => 'application/pdf',
            'Content-Disposition' => 'attachment; filename="odyssey-day-plan-'.$request->input('plan.date').'.pdf"',
        ]);
    }
}
