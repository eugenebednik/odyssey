<?php

namespace App\Integrations\Anthropic;

use Anthropic\Client;
use Anthropic\Core\Exceptions\APIConnectionException;
use Anthropic\Core\Exceptions\APIStatusException;
use Anthropic\Core\Exceptions\RateLimitException;
use App\Exceptions\UpstreamException;
use App\Integrations\Llm\StructuredLlm;
use Illuminate\Support\Facades\Log;
use Throwable;

/** Claude through the official Anthropic SDK, with schema-constrained JSON output. */
class ClaudeLlm extends StructuredLlm
{
    public function __construct(
        private readonly Client $client,
        private readonly string $model,
        private readonly string $effort,
        private readonly int $maxOutputTokens,
        int $maxSearches,
    ) {
        parent::__construct($maxSearches);
    }

    public function name(): string
    {
        return 'claude';
    }

    protected function generate(string $schemaName, string $system, string $user, array $schema): array
    {
        $outputConfig = ['format' => ['type' => 'json_schema', 'schema' => $schema]];
        if ($this->effort !== '') {
            $outputConfig['effort'] = $this->effort;
        }

        try {
            $message = $this->client->messages->create(
                model: $this->model,
                maxTokens: $this->maxOutputTokens,
                system: $system,
                messages: [['role' => 'user', 'content' => $user]],
                outputConfig: $outputConfig,
            );
        } catch (RateLimitException $e) {
            throw new UpstreamException('claude', 'HTTP 429 '.($e->type?->value ?? 'rate_limited'), $e);
        } catch (APIStatusException $e) {
            // The API's own message says why (e.g. "credit balance is too low"); it goes to logs only.
            $reason = is_array($e->body) ? (string) ($e->body['error']['message'] ?? '') : '';

            throw new UpstreamException('claude', trim('HTTP '.$e->status.' '.($e->type?->value ?? '').' — '.mb_substr($reason, 0, 160), ' —'), $e);
        } catch (APIConnectionException $e) {
            throw new UpstreamException('claude', 'Connection failed or timed out.', $e);
        } catch (Throwable $e) {
            throw new UpstreamException('claude', 'Request failed ('.$e::class.').');
        }

        // Debug level, so it is silent in production but can be switched on to watch spend.
        Log::debug('Claude usage.', [
            'step' => $schemaName,
            'model' => $message->model,
            'input' => $message->usage->inputTokens ?? null,
            'output' => $message->usage->outputTokens ?? null,
        ]);

        if ($message->stopReason === 'refusal') {
            throw new UpstreamException('claude', 'The model refused the request.');
        }

        // Thinking blocks may come first: take the text blocks only.
        $text = '';
        foreach ($message->content as $block) {
            if ($block->type === 'text') {
                $text .= $block->text;
            }
        }

        $data = json_decode($text, true);

        if (! is_array($data)) {
            throw new UpstreamException('claude', "No JSON in response (stop reason: {$message->stopReason}).");
        }

        return $data;
    }
}
