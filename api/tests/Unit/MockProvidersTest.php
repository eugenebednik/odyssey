<?php

use App\Domain\Coordinates;
use App\Domain\LocalDateTime;
use App\Domain\SearchPlan;
use App\Integrations\Mock\HeuristicLlm;
use App\Integrations\Mock\MockContext;
use App\Integrations\Mock\MockGeocoder;
use App\Integrations\Mock\MockPlaces;

describe('HeuristicLlm', function () {
    it('detects the intent from the prompt', function (string $prompt, string $intent) {
        $plan = (new HeuristicLlm)->plan($prompt, LocalDateTime::parse('2026-09-20T14:20'), null);

        expect($plan->intentKey)->toBe($intent)->and($plan->searches)->not->toBeEmpty();
    })->with([
        ['I want to bike today', 'cycling'],
        ['somewhere to go cycling', 'cycling'],
        ['I want to go see museums today', 'museums'],
        ['any good art galleries?', 'museums'],
        ["I'm here and I want to eat", 'eating'],
        ['restaurants that serve fish', 'eating'],
        ["I'm travelling — what's around me?", 'exploring'],
        ['surprise me', 'exploring'],
        // "restaurant" contains "art" — must not become museums
        ['restaurant', 'eating'],
    ]);

    it('ranks open, popular venues first and honours the limit', function () {
        $candidates = [
            ['id' => 'closed-star', 'kind' => 'A', 'status' => 'closed', 'statusRank' => 3, 'score' => 99, 'distanceMeters' => 10, 'about' => 'x'],
            ['id' => 'open-ok', 'kind' => 'B', 'status' => 'open', 'statusRank' => 0, 'score' => 10, 'distanceMeters' => 500, 'about' => 'y'],
            ['id' => 'open-great', 'kind' => 'C', 'status' => 'open', 'statusRank' => 0, 'score' => 40, 'distanceMeters' => 900, 'about' => null],
        ];
        $plan = new SearchPlan('eating', 'Eating · now', ['restaurant']);

        $curation = (new HeuristicLlm)->curate('food', $plan, LocalDateTime::parse('2026-09-20T14:20'), null, $candidates, 2);

        expect(array_column($curation->picks, 'id'))->toBe(['open-great', 'open-ok'])
            ->and($curation->picks[0]['blurb'])->toBe('')
            ->and($curation->summary)->toContain('2 places')->toContain('2 open')->toContain('14:20');
    });
});

describe('MockPlaces', function () {
    it('places deterministic venues inside the radius around the user', function () {
        $center = new Coordinates(48.8590, 2.3622);
        $places = (new MockPlaces)->searchMany(['museum'], $center, 1500, 20);

        expect($places)->toHaveCount(4);
        foreach ($places as $place) {
            expect($center->distanceTo($place->location))->toBeLessThanOrEqual(1500)
                ->and($place->id)->toStartWith('mock-')
                ->and($place->regularPeriods)->not->toBeNull();
        }

        expect((new MockPlaces)->searchMany(['museum'], $center, 1500, 20))->toEqual($places);
    });

    it('picks the venue set from the query and merges several queries', function () {
        $center = new Coordinates(0, 0);
        $mock = new MockPlaces;

        expect($mock->searchMany(['bike rental'], $center, 1000, 20)[0]->name)->toBe('Canal Path Cycles')
            ->and($mock->searchMany(['restaurant'], $center, 1000, 20)[0]->name)->toBe('Market Hall')
            ->and($mock->searchMany(['viewpoint'], $center, 1000, 20)[0]->name)->toBe('The Cathedral')
            ->and($mock->searchMany(['museum', 'restaurant'], $center, 1000, 20))->toHaveCount(8)
            ->and($mock->searchMany([], $center, 1000, 20))->toBe([])
            ->and($mock->searchMany(['museum'], $center, 1000, 2))->toHaveCount(2);
    });

    it('survives the poles and the antimeridian', function () {
        foreach ([new Coordinates(89.99, 0), new Coordinates(-89.99, 10), new Coordinates(0, 179.999), new Coordinates(0, -179.999)] as $center) {
            expect((new MockPlaces)->searchMany(['park'], $center, 50_000, 20))->toHaveCount(4);
        }
    });
});

describe('MockGeocoder', function () {
    it('finds known places ignoring accents, case and punctuation', function (string $query, string $label) {
        expect((new MockGeocoder)->search($query)[0]['label'])->toBe($label);
    })->with([
        ['Lisbon · Alfama', 'Alfama · Lisbon'],
        ['porto ribeira', 'Ribeira · Porto'],
        ['Barcelona · Gràcia', 'Gràcia · Barcelona'],
        ['gracia', 'Gràcia · Barcelona'],
        ['TOKYO', 'Shibuya · Tokyo'],
    ]);

    it('returns nothing for unknown places', function () {
        expect((new MockGeocoder)->search('Atlantis'))->toBe([])
            ->and((new MockGeocoder)->search('···'))->toBe([]);
    });

    it('reverse geocodes to the nearest known place within 50 km', function () {
        expect((new MockGeocoder)->reverse(new Coordinates(38.72, -9.14)))->toBe('Alfama · Lisbon')
            ->and((new MockGeocoder)->reverse(new Coordinates(0, 0)))->toBeNull();
    });
});

it('mock context reports pleasant weather and a timezone near known cities', function () {
    expect((new MockContext)->conditions(new Coordinates(0, 0)))
        ->toBe(['temperatureC' => 22.0, 'condition' => 'Clear', 'timeZone' => null])
        ->and((new MockContext)->conditions(new Coordinates(35.66, 139.70))['timeZone'])->toBe('Asia/Tokyo')
        ->and((new MockContext)->conditions(new Coordinates(41.15, -8.61))['timeZone'])->toBe('Europe/Lisbon');
});
