<?php

namespace App\Http\Controllers;

use App\Domain\LegalContent;
use Illuminate\Http\JsonResponse;
use Illuminate\Http\Request;

class LegalController extends Controller
{
    /**
     * Public: a legal notice nobody can read without a token would be a poor notice.
     *
     * It holds no personal data, so anyone may keep a copy, but they have to ask whether it is
     * still the newest: a policy that changed today must not be read in yesterday's words. With
     * the ETag that costs a 304 and no body at all.
     */
    public function __invoke(Request $request): JsonResponse
    {
        $payload = LegalContent::toArray();
        $etag = '"'.substr(hash('sha256', (string) json_encode($payload)), 0, 32).'"';
        $policy = 'public, no-cache';

        $matches = array_map('trim', explode(',', (string) $request->headers->get('If-None-Match')));

        if (in_array($etag, $matches, true)) {
            return response()->json(null, 304)->withHeaders(['Cache-Control' => $policy, 'ETag' => $etag]);
        }

        return response()->json($payload)->withHeaders(['Cache-Control' => $policy, 'ETag' => $etag]);
    }
}
