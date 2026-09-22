<?php

namespace App\Http\Controllers;

use App\Domain\LegalContent;
use Illuminate\Http\JsonResponse;
use Illuminate\Http\Request;

class LegalController extends Controller
{
    private const MAX_AGE = 86_400;

    /**
     * Public: a legal notice nobody can read without a token would be a poor notice.
     *
     * It holds no personal data and changes about once a year, so it is cacheable for a
     * day and revalidates with an ETag — a repeat visit costs a 304 and no body at all.
     */
    public function __invoke(Request $request): JsonResponse
    {
        $payload = LegalContent::toArray();
        $etag = '"'.substr(hash('sha256', (string) json_encode($payload)), 0, 32).'"';
        $policy = 'public, max-age='.self::MAX_AGE.', stale-while-revalidate=604800';

        $matches = array_map('trim', explode(',', (string) $request->headers->get('If-None-Match')));

        if (in_array($etag, $matches, true)) {
            return response()->json(null, 304)->withHeaders(['Cache-Control' => $policy, 'ETag' => $etag]);
        }

        return response()->json($payload)->withHeaders(['Cache-Control' => $policy, 'ETag' => $etag]);
    }
}
