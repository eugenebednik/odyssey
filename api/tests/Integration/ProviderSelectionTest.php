<?php

use App\Contracts\ContextProvider;
use App\Contracts\GeocodingProvider;
use App\Contracts\LlmProvider;
use App\Contracts\PlacesProvider;
use App\Integrations\Anthropic\ClaudeLlm;
use App\Integrations\Gemini\GeminiLlm;
use App\Integrations\Google\GoogleGeocoder;
use App\Integrations\Google\GooglePlaces;
use App\Integrations\Google\GoogleWeather;
use App\Integrations\Mock\HeuristicLlm;
use App\Integrations\Mock\MockContext;
use App\Integrations\Mock\MockGeocoder;
use App\Integrations\Mock\MockPlaces;
use App\Integrations\OpenAi\OpenAiLlm;

function resolveFresh(string $contract): object
{
    app()->forgetInstance($contract);

    return app($contract);
}

it('defaults to Claude Sonnet, with GPT-5.5 (medium reasoning) and Gemini as alternatives', function () {
    expect(config('odyssey.llm.provider'))->toBe('claude')
        ->and(config('odyssey.anthropic.model'))->toBe('claude-sonnet-5-6')
        ->and(config('odyssey.anthropic.effort'))->toBe('medium')
        ->and(config('odyssey.openai.model'))->toBe('gpt-5.5')
        ->and(config('odyssey.openai.reasoning_effort'))->toBe('medium');
});

it('runs entirely on mocks without keys', function () {
    config(['odyssey.provider_mode' => 'auto']);

    expect(resolveFresh(LlmProvider::class))->toBeInstanceOf(HeuristicLlm::class)
        ->and(resolveFresh(PlacesProvider::class))->toBeInstanceOf(MockPlaces::class)
        ->and(resolveFresh(GeocodingProvider::class))->toBeInstanceOf(MockGeocoder::class)
        ->and(resolveFresh(ContextProvider::class))->toBeInstanceOf(MockContext::class);
});

it('goes live per service as soon as its key is present', function () {
    config(['odyssey.provider_mode' => 'auto', 'odyssey.anthropic.key' => 'sk-ant-x', 'odyssey.google.maps_key' => 'AIza-x']);

    expect(resolveFresh(LlmProvider::class))->toBeInstanceOf(ClaudeLlm::class)
        ->and(resolveFresh(PlacesProvider::class))->toBeInstanceOf(GooglePlaces::class)
        ->and(resolveFresh(GeocodingProvider::class))->toBeInstanceOf(GoogleGeocoder::class)
        ->and(resolveFresh(ContextProvider::class))->toBeInstanceOf(GoogleWeather::class);
});

it('switches the LLM with one setting', function () {
    config(['odyssey.provider_mode' => 'auto', 'odyssey.llm.provider' => 'gemini', 'odyssey.gemini.key' => 'gm-x', 'odyssey.openai.key' => 'sk-x']);
    expect(resolveFresh(LlmProvider::class))->toBeInstanceOf(GeminiLlm::class);

    config(['odyssey.llm.provider' => 'openai']);
    expect(resolveFresh(LlmProvider::class))->toBeInstanceOf(OpenAiLlm::class);

    config(['odyssey.llm.provider' => 'llama']);
    expect(fn () => resolveFresh(LlmProvider::class))->toThrow(RuntimeException::class, 'Unknown LLM_PROVIDER');
});

it('can turn the weather API off independently', function () {
    config(['odyssey.provider_mode' => 'auto', 'odyssey.google.maps_key' => 'AIza-x', 'odyssey.google.weather_enabled' => false]);

    expect(resolveFresh(ContextProvider::class))->toBeInstanceOf(MockContext::class);
});

it('forces mocks even when keys exist', function () {
    config(['odyssey.provider_mode' => 'mock', 'odyssey.anthropic.key' => 'sk-ant-x', 'odyssey.google.maps_key' => 'AIza-x']);

    expect(resolveFresh(LlmProvider::class))->toBeInstanceOf(HeuristicLlm::class)
        ->and(resolveFresh(PlacesProvider::class))->toBeInstanceOf(MockPlaces::class);
});

it('refuses to start live mode without keys', function () {
    config(['odyssey.provider_mode' => 'live']);

    expect(fn () => resolveFresh(PlacesProvider::class))->toThrow(RuntimeException::class, 'requires an API key');
});

it('never serves fake data in production', function () {
    app()->detectEnvironment(fn () => 'production');

    config(['odyssey.provider_mode' => 'auto']);
    expect(fn () => resolveFresh(PlacesProvider::class))->toThrow(RuntimeException::class, 'requires an API key')
        ->and(fn () => resolveFresh(LlmProvider::class))->toThrow(RuntimeException::class, 'requires an API key');

    config(['odyssey.provider_mode' => 'mock']);
    expect(fn () => resolveFresh(GeocodingProvider::class))->toThrow(RuntimeException::class, 'not allowed in production');
});
