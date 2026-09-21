<?php

namespace App\Integrations\Gemini;

use App\Exceptions\UpstreamException;
use App\Integrations\Llm\StructuredLlm;
use Illuminate\Http\Client\ConnectionException;
use Illuminate\Http\Client\Factory as Http;

/**
 * Gemini over the REST generateContent endpoint with schema-constrained JSON.
 * The key goes in a header (never the URL) so it cannot leak into logs.
 */
class GeminiLlm extends StructuredLlm
{
    private const ENDPOINT = 'https://generativelanguage.googleapis.com/v1beta/models/%s:generateContent';

    public function __construct(
        private readonly Http $http,
        private readonly string $apiKey,
        private readonly string $model,
        private readonly float $timeout,
        private readonly float $temperature,
        private readonly int $maxOutputTokens,
        int $maxSearches,
    ) {
        parent::__construct($maxSearches);
    }

    public function name(): string
    {
        return 'gemini';
    }

    protected function generate(string $schemaName, string $system, string $user, array $schema): array
    {
        try {
            $response = $this->http
                ->withHeaders(['x-goog-api-key' => $this->apiKey])
                ->timeout($this->timeout)
                ->connectTimeout(5)
                ->asJson()
                ->post(sprintf(self::ENDPOINT, rawurlencode($this->model)), [
                    'systemInstruction' => ['parts' => [['text' => $system]]],
                    'contents' => [['role' => 'user', 'parts' => [['text' => $user]]]],
                    'generationConfig' => [
                        'temperature' => $this->temperature,
                        'maxOutputTokens' => $this->maxOutputTokens,
                        'responseMimeType' => 'application/json',
                        'responseSchema' => self::toGeminiSchema($schema),
                    ],
                ]);
        } catch (ConnectionException $e) {
            throw new UpstreamException('gemini', 'Connection failed or timed out.', $e);
        }

        if ($response->failed()) {
            throw new UpstreamException('gemini', 'HTTP '.$response->status().' '.$response->json('error.status', ''));
        }

        $candidate = $response->json('candidates.0');
        $text = collect($candidate['content']['parts'] ?? [])->pluck('text')->filter()->implode('');
        $data = json_decode($text, true);

        if (! is_array($data)) {
            $reason = $candidate['finishReason'] ?? $response->json('promptFeedback.blockReason', 'unknown');

            throw new UpstreamException('gemini', "No JSON in response (finish reason: $reason).");
        }

        return $data;
    }

    /**
     * Gemini's responseSchema is an OpenAPI subset: upper-case type names and
     * no additionalProperties.
     *
     * @param  array<string, mixed>  $schema
     * @return array<string, mixed>
     */
    public static function toGeminiSchema(array $schema): array
    {
        unset($schema['additionalProperties']);

        if (is_string($schema['type'] ?? null)) {
            $schema['type'] = strtoupper($schema['type']);
        }
        if (isset($schema['items'])) {
            $schema['items'] = self::toGeminiSchema($schema['items']);
        }
        foreach ($schema['properties'] ?? [] as $name => $property) {
            $schema['properties'][$name] = self::toGeminiSchema($property);
        }

        return $schema;
    }
}
