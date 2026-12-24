<?php

use App\Domain\LegalContent;

/**
 * Writes the texts of api/app/Domain/LegalContent.php into the copies the clients ship with, so that
 * How it works, Privacy, Cookies and Terms open at once and without a connection.
 *
 *     php scripts/sync-legal.php
 *
 * Run it after every change of the texts. api/tests/Feature/LegalTest.php fails while a copy is behind.
 */

require __DIR__.'/../api/vendor/autoload.php';

$root = dirname(__DIR__);
$json = json_encode(LegalContent::toArray(), JSON_THROW_ON_ERROR | JSON_PRETTY_PRINT | JSON_UNESCAPED_SLASHES | JSON_UNESCAPED_UNICODE);
$narrow = preg_replace_callback('/^ +/m', fn (array $m) => str_repeat(' ', intdiv(strlen($m[0]), 2)), $json);

/** Replaces what stands between two markers of a source file, and refuses if they are not there. */
$between = function (string $path, string $start, string $end, string $text) use ($root): void {
    $source = file_get_contents("$root/$path");
    $from = strpos($source, $start);
    $to = $from === false ? false : strpos($source, $end, $from + strlen($start));
    if ($to === false) {
        fwrite(STDERR, "No place for the texts in $path\n");
        exit(1);
    }
    file_put_contents("$root/$path", substr($source, 0, $from + strlen($start)).$text.substr($source, $to));
    echo "$path\n";
};

$web = "$root/web/app/lib/legalBundle.ts";
$head = 'export const BUNDLED_LEGAL: LegalContent = ';
$source = file_get_contents($web);
file_put_contents($web, substr($source, 0, strpos($source, $head) + strlen($head)).$narrow."\n");
echo "web/app/lib/legalBundle.ts\n";

$between('ios/OdysseyKit/Sources/OdysseyKit/Legal.swift', "static let bundledJSON = #\"\"\"\n", "    \"\"\"#\n", preg_replace('/^/m', '    ', $narrow)."\n");

file_put_contents("$root/android/core/src/main/resources/com/eugenebednik/odyssey/core/legal-bundled.json", $json."\n");
echo "android/core/src/main/resources/com/eugenebednik/odyssey/core/legal-bundled.json\n";
