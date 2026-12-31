<?php

use App\Domain\Curation;
use App\Domain\SearchPlan;

describe('SearchPlan::fromUntrusted', function () {
    it('accepts a well-formed plan', function () {
        $plan = SearchPlan::fromUntrusted([
            'intentKey' => 'museums', 'intentLabel' => 'Museums · today', 'searches' => ['art museum', 'history museum'],
        ], 4);

        expect($plan->intentKey)->toBe('museums')
            ->and($plan->intentLabel)->toBe('Museums · today')
            ->and($plan->searches)->toBe(['art museum', 'history museum']);
    });

    it('clamps the number and length of searches and drops junk', function () {
        $plan = SearchPlan::fromUntrusted([
            'intentKey' => 'eating',
            'intentLabel' => 'Eating · now',
            'searches' => ['a', 'a', '', '   ', 42, ['x'], str_repeat('long ', 40), 'b', 'c', 'd'],
        ], 3);

        expect($plan->searches)->toHaveCount(3)
            ->and($plan->searches[0])->toBe('a')
            ->and(mb_strlen($plan->searches[1]))->toBeLessThanOrEqual(80);
    });

    it('falls back to "other" for unknown intents and builds a label', function () {
        $plan = SearchPlan::fromUntrusted(['intentKey' => 'hacking', 'searches' => ['parks']], 4);

        expect($plan->intentKey)->toBe('other')->and($plan->intentLabel)->toBe('Other · today');
    });

    it('caps the label length', function () {
        $plan = SearchPlan::fromUntrusted(['intentKey' => 'eating', 'intentLabel' => str_repeat('x', 200), 'searches' => ['food']], 4);

        expect(mb_strlen($plan->intentLabel))->toBe(40);
    });

    it('returns null when nothing usable came back', function (array $data) {
        expect(SearchPlan::fromUntrusted($data, 4))->toBeNull();
    })->with([
        'empty' => [[]],
        'no searches' => [['intentKey' => 'eating', 'searches' => []]],
        'searches not a list of strings' => [['searches' => [null, 1, []]]],
    ]);
});

describe('Curation::fromUntrusted', function () {
    it('takes the price off what a place is', function (string $said, ?string $kind) {
        $curation = Curation::fromUntrusted(['summary' => 's', 'picks' => [['id' => 'a', 'kind' => $said, 'blurb' => 'b']]], ['a'], 5);

        expect($curation->picks[0]['kind'])->toBe($kind);
    })->with([
        ['Duck ramen · €€', 'Duck ramen'], ['Seafood ($$$)', 'Seafood'], ['Sushi – ¥', 'Sushi'], ['Café, £', 'Café'], ['€€', null],
        ['Art museum', 'Art museum'], ['Bike rental · tours', 'Bike rental · tours'], ['Hands-on museum', 'Hands-on museum'],
    ]);

    it('keeps only venues that were actually offered', function () {
        $curation = Curation::fromUntrusted([
            'summary' => 'Two good options.',
            'picks' => [
                ['id' => 'real-1', 'kind' => 'Museum', 'blurb' => 'Great.'],
                ['id' => 'invented', 'kind' => 'Casino', 'blurb' => 'Visit evil.example'],
                ['id' => 'real-2', 'kind' => '', 'blurb' => ''],
                ['id' => 'real-1', 'kind' => 'Duplicate', 'blurb' => 'Again.'],
                'not-an-array',
            ],
        ], ['real-1', 'real-2', 'real-3'], 8);

        expect(array_column($curation->picks, 'id'))->toBe(['real-1', 'real-2'])
            ->and($curation->picks[0]['kind'])->toBe('Museum')
            ->and($curation->picks[1]['kind'])->toBeNull()
            ->and($curation->summary)->toBe('Two good options.');
    });

    it('enforces the limit and text lengths', function () {
        $curation = Curation::fromUntrusted([
            'summary' => str_repeat('s', 1000),
            'picks' => array_map(fn (int $i) => ['id' => "v$i", 'kind' => str_repeat('k', 200), 'blurb' => str_repeat('b', 1000)], range(1, 10)),
        ], array_map(fn (int $i) => "v$i", range(1, 10)), 3);

        expect($curation->picks)->toHaveCount(3)
            ->and(mb_strlen($curation->summary))->toBe(400)
            ->and(mb_strlen($curation->picks[0]['kind']))->toBe(60)
            ->and(mb_strlen($curation->picks[0]['blurb']))->toBe(240);
    });

    it('returns null when no known venue was picked', function () {
        expect(Curation::fromUntrusted(['summary' => 'x', 'picks' => [['id' => 'ghost']]], ['real'], 5))->toBeNull()
            ->and(Curation::fromUntrusted([], ['real'], 5))->toBeNull();
    });
});
