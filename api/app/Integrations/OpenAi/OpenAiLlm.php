<?php

namespace App\Integrations\OpenAi;

use App\Exceptions\UpstreamException;
use App\Integrations\Llm\StructuredLlm;
use Illuminate\Http\Client\ConnectionException;
use Illuminate\Http\Client\Factory as Http;

/** OpenAI Responses API with strict JSON-schema output and configurable reasoning effort. */
class OpenAiLlm extends StructuredLlm
{
    public function __construct(
        private readonly Http $http,
        private readonly string $apiKey,
        private readonly string $model,
        private readonly string $reasoningEffort,
        private readonly float $timeout,
        private readonly int $maxOutputTokens,
        private readonly string $baseUrl,
        int $maxSearches,
    ) {
        parent::__construct($maxSearches);
    }

    public function name(): string
    {
        return 'openai';
    }

    protected function generate(string $schemaName, string $system, string $user, array $schema): array
    {
        $payload = [
            'model' => $this->model,
            'instructions' => $system,
            'input' => $user,
            'max_output_tokens' => $this->maxOutputTokens,
            'store' => false, // do not retain traveller prompts on OpenAI's side
            'text' => ['format' => [
                'type' => 'json_schema',
                'name' => $schemaName,
                'strict' => true,
                'schema' => $schema,
            ]],
        ];

        if ($this->reasoningEffort !== '' && $this->reasoningEffort !== 'none') {
            $payload['reasoning'] = ['effort' => $this->reasoningEffort];
        }

        try {
            $response = $this->http
                ->withToken($this->apiKey)
                ->timeout($this->timeout)
                ->connectTimeout(5)
                ->asJson()
                ->post(rtrim($this->baseUrl, '/').'/responses', $payload);
        } catch (ConnectionException $e) {
            throw new UpstreamException('openai', 'Connection failed or timed out.', $e);
        }

        if ($response->failed()) {
            throw new UpstreamException('openai', 'HTTP '.$response->status().' '.$response->json('error.code', ''));
        }

        $text = '';
        foreach ((array) $response->json('output', []) as $item) {
            if (($item['type'] ?? null) !== 'message') {
                continue;
            }
            foreach ((array) ($item['content'] ?? []) as $part) {
                if (($part['type'] ?? null) === 'refusal') {
                    throw new UpstreamException('openai', 'The model refused the request.');
                }
                if (($part['type'] ?? null) === 'output_text') {
                    $text .= $part['text'] ?? '';
                }
            }
        }

        $data = json_decode($text, true);

        if (! is_array($data)) {
            $reason = $response->json('incomplete_details.reason') ?? $response->json('status', 'unknown');

            throw new UpstreamException('openai', "No JSON in response ($reason).");
        }

        return $data;
    }
}
