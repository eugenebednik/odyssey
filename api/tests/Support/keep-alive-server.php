<?php

// A small HTTP server for KeptConnectionsTest. It keeps every connection open and says in
// each answer how many connections it has accepted so far, which is how the test sees
// whether a call arrived on a new connection or on a kept one. It prints its address on the
// first line and stops by itself after 30 seconds.

$server = stream_socket_server('tcp://127.0.0.1:0', $errno, $error);

if ($server === false) {
    fwrite(STDERR, "could not listen: $error\n");
    exit(1);
}

echo stream_socket_get_name($server, false), "\n";

$clients = [];
$accepted = 0;
$deadline = time() + 30;

while (time() < $deadline) {
    $read = [$server, ...$clients];
    $write = $except = null;

    if (stream_select($read, $write, $except, 1) < 1) {
        continue;
    }

    foreach ($read as $stream) {
        if ($stream === $server) {
            $clients[] = stream_socket_accept($server);
            $accepted++;

            continue;
        }

        $request = fread($stream, 8192);

        if ($request === '' || $request === false) {
            fclose($stream);
            $clients = array_values(array_filter($clients, fn ($client) => $client !== $stream));

            continue;
        }

        $body = json_encode(['connections' => $accepted]);

        fwrite($stream, "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ".strlen($body)."\r\nConnection: keep-alive\r\n\r\n".$body);
    }
}
