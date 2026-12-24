<?php

namespace App\Providers;

use Anthropic\Client as AnthropicClient;
use App\Contracts\ContextProvider;
use App\Contracts\DayPlanner;
use App\Contracts\GeocodingProvider;
use App\Contracts\IdentityVerifier;
use App\Contracts\LlmProvider;
use App\Contracts\PlacesProvider;
use App\Contracts\RoutePlanner;
use App\Contracts\TravelTimeProvider;
use App\Integrations\Anthropic\ClaudeLlm;
use App\Integrations\Gemini\GeminiLlm;
use App\Integrations\Google\GoogleAuth;
use App\Integrations\Google\GoogleGeocoder;
use App\Integrations\Google\GooglePlaces;
use App\Integrations\Google\GoogleRoutes;
use App\Integrations\Google\GoogleWeather;
use App\Integrations\Http\KeepAliveHttpFactory;
use App\Integrations\Http\OutboundConnections;
use App\Integrations\Http\OwnAddress;
use App\Integrations\Identity\AppleRevoker;
use App\Integrations\Identity\OidcVerifier;
use App\Integrations\Mock\EstimatedTravel;
use App\Integrations\Mock\HeuristicLlm;
use App\Integrations\Mock\MockContext;
use App\Integrations\Mock\MockGeocoder;
use App\Integrations\Mock\MockIdentity;
use App\Integrations\Mock\MockPlaces;
use App\Integrations\OpenAi\OpenAiLlm;
use App\Services\AccountService;
use App\Services\ContextService;
use App\Services\DayPlanService;
use App\Services\LocationService;
use App\Services\ResponseCache;
use App\Services\SharedPlanService;
use App\Services\TokenService;
use App\Services\TravelTimeService;
use App\Services\TripModerationService;
use App\Services\TripRouteService;
use App\Services\TripService;
use App\Services\VenueSearchService;
use GuzzleHttp\Client as GuzzleClient;
use GuzzleHttp\HandlerStack;
use Illuminate\Cache\RateLimiting\Limit;
use Illuminate\Contracts\Cache\Factory as CacheFactory;
use Illuminate\Contracts\Events\Dispatcher;
use Illuminate\Contracts\Foundation\Application;
use Illuminate\Http\Client\Factory as Http;
use Illuminate\Http\Middleware\TrustProxies;
use Illuminate\Http\Request;
use Illuminate\Support\Facades\RateLimiter;
use Illuminate\Support\ServiceProvider;
use RuntimeException;
use Throwable;

class AppServiceProvider extends ServiceProvider
{
    public function register(): void
    {
        // Every outbound HTTP call (Google, the model provider, the sign-in keys) goes through
        // one kept handler, so that a worker reuses its connections instead of opening a new
        // one per call. See OutboundConnections.
        $this->app->singleton(OutboundConnections::class, fn () => new OutboundConnections(
            (float) config('odyssey.connections.max_idle_seconds', 30),
        ));

        $this->app->singleton(Http::class, fn (Application $app) => new KeepAliveHttpFactory(
            $app->make(OutboundConnections::class),
            $app->make(Dispatcher::class),
        ));
        $this->app->bind(OwnAddress::class, fn (Application $app) => new OwnAddress($app->make(Http::class), (string) config('odyssey.trips.own_address')));

        $this->app->singleton(TokenService::class, function (): TokenService {
            $config = config('odyssey.session');
            $secret = (string) ($config['secret'] ?: hash_hmac('sha256', 'odyssey-session-tokens', (string) config('app.key')));

            return new TokenService($secret, $config['ttl'], $config['issuer'], $config['audience'], $config['account_ttl']);
        });

        $this->app->singleton(TripService::class, fn (Application $app) => new TripService(
            config('odyssey.trips'), $app->make(TripModerationService::class),
        ));
        // Built per request, as anything new should be under Octane. It holds only config, but
        // nothing gains from it outliving the request.
        $this->app->bind(SharedPlanService::class, fn () => new SharedPlanService(config('odyssey.trips')));

        $this->app->singleton(AccountService::class, function (Application $app): AccountService {
            $verifiers = $this->identityVerifiers($app);
            $apple = config('odyssey.identity.apple');

            return new AccountService($verifiers, new AppleRevoker(
                $app->make(Http::class),
                $verifiers['apple'] ?? null,
                (string) $apple['team_id'],
                (string) $apple['key_id'],
                (string) $apple['private_key'],
                config('odyssey.trips.web_url').'/',
            ));
        });

        $this->app->singleton(ResponseCache::class, fn (Application $app) => new ResponseCache(
            $app->make(CacheFactory::class), config('odyssey.cache'),
        ));

        $this->app->singleton(LlmProvider::class, fn (Application $app) => $this->llm($app));

        $this->app->singleton(GoogleAuth::class, fn (Application $app) => new GoogleAuth(
            config('odyssey.google.maps_key'),
            GoogleAuth::parseServiceAccount(config('odyssey.google.service_account_json'), config('odyssey.google.service_account_file')),
            $app->make(Http::class),
            $app->make('cache.store'),
            (string) config('odyssey.google.auth', 'auto'),
        ));

        // Places, Routes and Weather accept a key or a service account.
        $google = fn (string $class) => fn (Application $app) => new $class(
            $app->make(Http::class),
            $app->make(GoogleAuth::class),
            config('odyssey.google.timeout'),
            config('odyssey.google.language'),
        );
        $googleCredential = fn (Application $app) => $app->make(GoogleAuth::class)->isConfigured() ? 'configured' : null;

        $this->app->singleton(PlacesProvider::class, fn (Application $app) => $this->live('places', $googleCredential($app))
            ? $google(GooglePlaces::class)($app) : new MockPlaces);

        $this->app->singleton(GeocodingProvider::class, fn (Application $app) => $this->live('geocoding', config('odyssey.google.maps_key'))
            ? new GoogleGeocoder($app->make(Http::class), config('odyssey.google.maps_key'), config('odyssey.google.timeout'), config('odyssey.google.language'))
            : new MockGeocoder);

        $this->app->singleton(ContextProvider::class, fn (Application $app) => config('odyssey.google.weather_enabled') && $this->live('weather', $googleCredential($app))
            ? $google(GoogleWeather::class)($app) : new MockContext);

        $this->app->singleton(TravelTimeProvider::class, fn (Application $app) => config('odyssey.google.routes_enabled') && $this->live('routes', $googleCredential($app))
            ? $google(GoogleRoutes::class)($app) : new EstimatedTravel);

        // The same provider when it can route, a straight-line stand-in when it cannot. Bound
        // rather than resolved inline because members' own routes need it too, and two places
        // choosing a fallback differently is how they drift apart.
        $this->app->singleton(RoutePlanner::class, function (Application $app): RoutePlanner {
            $travel = $app->make(TravelTimeProvider::class);

            return $travel instanceof RoutePlanner ? $travel : new EstimatedTravel;
        });

        $this->app->singleton(TripRouteService::class, fn (Application $app) => new TripRouteService(
            $app->make(RoutePlanner::class),
        ));

        $this->app->singleton(TravelTimeService::class, fn (Application $app) => new TravelTimeService(
            $app->make(TravelTimeProvider::class),
            new EstimatedTravel,
            $app->make(ResponseCache::class),
            (int) config('odyssey.cache.coordinate_precision'),
        ));

        $this->app->singleton(DayPlanService::class, function (Application $app): DayPlanService {
            $llm = $app->make(LlmProvider::class);

            return new DayPlanService(
                $llm instanceof DayPlanner ? $llm : new HeuristicLlm,
                $app->make(RoutePlanner::class),
                new HeuristicLlm,
                new EstimatedTravel,
                $app->make(ResponseCache::class),
            );
        });

        $this->app->singleton(VenueSearchService::class, fn (Application $app) => new VenueSearchService(
            $app->make(LlmProvider::class),
            $app->make(PlacesProvider::class),
            new HeuristicLlm,
            $app->make(ResponseCache::class),
            config('odyssey.search') + [
                'coordinate_precision' => config('odyssey.cache.coordinate_precision'),
                'time_bucket_minutes' => config('odyssey.cache.time_bucket_minutes'),
            ],
        ));

        $this->app->singleton(LocationService::class, fn (Application $app) => new LocationService(
            $app->make(GeocodingProvider::class),
            $app->make(ResponseCache::class),
            (int) config('odyssey.cache.coordinate_precision'),
        ));

        $this->app->singleton(ContextService::class, fn (Application $app) => new ContextService(
            $app->make(ContextProvider::class),
            $app->make(ResponseCache::class),
        ));
    }

    public function boot(): void
    {
        $this->configureTrustedProxies();

        $byIp = fn (string $name) => fn (Request $request) => Limit::perMinute(
            max(1, (int) config("odyssey.rate_limits.$name")),
        )->by($name.'|'.$request->ip());

        RateLimiter::for('global', $byIp('global'));
        // Changing a day by hand asks no model, and somebody tapping "stay longer" must not use up
        // their searches with it. Only on the one path: the flag says nothing anywhere else.
        RateLimiter::for('search', fn (Request $request) => $byIp(
            $request->is('v1/plans') && $request->boolean('keepOrder') ? 'plan_edit' : 'search',
        )($request));
        RateLimiter::for('session', $byIp('session'));

        // Trip traffic is counted per member, with a wide per-IP ceiling behind it, because a
        // group travelling together shares one address — see config/odyssey.php.
        //
        // The member is named by the trip pass rather than read off the request, because
        // Laravel sorts ThrottleRequests ahead of our own middleware: by the time
        // ResolveTripMember has established who this is, the counting has already happened.
        // Verifying here costs a signature check and no query, and a pass that does not verify
        // falls back to the address, so hammering with forged passes is still bounded.
        $byMember = fn (string $name) => fn (Request $request) => [
            Limit::perMinute(max(1, (int) config("odyssey.rate_limits.{$name}_member")))
                ->by("$name-member|".($this->tripMemberId($request) ?? 'ip:'.$request->ip())),
            Limit::perMinute(max(1, (int) config("odyssey.rate_limits.{$name}_ip")))
                ->by("$name-ip|".$request->ip()),
        ];

        RateLimiter::for('trip', $byMember('trip'));
        // On top of that one: each way to the group is a route somebody pays for.
        RateLimiter::for('trip_route', $byMember('trip_route'));
    }

    /** The member a trip pass names, or null if there is no valid pass to read it from. */
    private function tripMemberId(Request $request): ?string
    {
        $pass = (string) $request->header('X-Trip-Token', '');

        if ($pass === '') {
            return null;
        }

        try {
            $claims = $this->app->make(TokenService::class)->verify($pass, TokenService::TYPE_TRIP);
        } catch (Throwable) {
            return null;
        }

        $subject = $claims['sub'] ?? null;

        return is_string($subject) && $subject !== '' ? $subject : null;
    }

    private function llm(Application $app): LlmProvider
    {
        $provider = (string) config('odyssey.llm.provider');
        $http = $app->make(Http::class);
        $maxTokens = (int) config('odyssey.llm.max_output_tokens');
        $maxSearches = (int) config('odyssey.search.max_searches');

        return match ($provider) {
            'claude' => $this->live('claude', config('odyssey.anthropic.key'))
                ? new ClaudeLlm(
                    new AnthropicClient(
                        apiKey: config('odyssey.anthropic.key'),
                        requestOptions: [
                            'maxRetries' => 1,
                            // An org-level key is rejected without this; a workspace-scoped key needs no header.
                            'extraHeaders' => array_filter(['anthropic-workspace-id' => config('odyssey.anthropic.workspace_id')]),
                            // The SDK leaves enforcing timeouts to the HTTP client. The client
                            // is its own, on the connections every other call shares.
                            'transporter' => new GuzzleClient([
                                'handler' => HandlerStack::create($app->make(OutboundConnections::class)),
                                'timeout' => (float) config('odyssey.anthropic.timeout'),
                                'connect_timeout' => 5,
                            ]),
                        ],
                    ),
                    config('odyssey.anthropic.model'),
                    (string) config('odyssey.anthropic.effort'),
                    $maxTokens,
                    $maxSearches,
                )
                : new HeuristicLlm,
            'openai' => $this->live('openai', config('odyssey.openai.key'))
                ? new OpenAiLlm(
                    $http,
                    config('odyssey.openai.key'),
                    config('odyssey.openai.model'),
                    (string) config('odyssey.openai.reasoning_effort'),
                    config('odyssey.openai.timeout'),
                    $maxTokens,
                    config('odyssey.openai.base_url'),
                    $maxSearches,
                )
                : new HeuristicLlm,
            'gemini' => $this->live('gemini', config('odyssey.gemini.key'))
                ? new GeminiLlm(
                    $http,
                    config('odyssey.gemini.key'),
                    config('odyssey.gemini.model'),
                    config('odyssey.gemini.timeout'),
                    config('odyssey.gemini.temperature'),
                    $maxTokens,
                    $maxSearches,
                )
                : new HeuristicLlm,
            default => throw new RuntimeException("Unknown LLM_PROVIDER [$provider]. Use claude, openai or gemini."),
        };
    }

    /**
     * Should the real integration be used? Production never silently falls back
     * to fake data: a missing key there is a deployment error.
     */
    /**
     * One verifier per configured provider. A provider with no client ids is simply absent, so
     * the clients can ask what sign-in options exist rather than offering a button that fails.
     *
     * @return array<string, IdentityVerifier>
     */
    private function identityVerifiers(Application $app): array
    {
        $verifiers = [];

        foreach (['apple', 'google'] as $provider) {
            $settings = config("odyssey.identity.$provider");
            $clientIds = $settings['client_ids'] ?? [];

            if ($clientIds === []) {
                // Sign-in is optional: it unlocks hosting a trip and saving a plan, and nothing
                // else. So an unconfigured provider is simply absent — the endpoint answers
                // sign_in_unavailable — rather than taking the whole API down and with it the
                // anonymous planning that needs no account at all.
                if (! $this->app->isProduction() && config('odyssey.provider_mode') !== 'live') {
                    $verifiers[$provider] = new MockIdentity($provider);
                }

                continue;
            }

            $verifiers[$provider] = new OidcVerifier(
                $app->make(Http::class),
                $app->make(CacheFactory::class)->store(),
                $provider,
                $settings['issuers'],
                $clientIds,
                $settings['jwks_url'],
                (int) config('odyssey.google.timeout', 6),
            );
        }

        return $verifiers;
    }

    private function live(string $service, ?string $key): bool
    {
        $mode = config('odyssey.provider_mode', 'auto');
        $hasKey = is_string($key) && $key !== '';

        if ($mode === 'mock') {
            if ($this->app->isProduction()) {
                throw new RuntimeException('Mock providers are not allowed in production.');
            }

            return false;
        }

        if (! $hasKey && ($mode === 'live' || $this->app->isProduction())) {
            throw new RuntimeException("The $service provider requires an API key (see .env.example).");
        }

        return $hasKey;
    }

    /**
     * Forwarded headers are only honoured from proxies we were told about —
     * otherwise a client could choose its own rate-limit bucket.
     */
    private function configureTrustedProxies(): void
    {
        $proxies = (string) config('odyssey.trusted_proxies', '');

        if ($proxies !== '') {
            TrustProxies::at($proxies === '*' ? '*' : array_map('trim', explode(',', $proxies)));
        }
    }
}
