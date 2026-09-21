<?php

return [

    // The API stores nothing; this only exists to switch off the framework's
    // public "storage/{path}" file-serving route.
    'default' => 'local',

    'disks' => [
        'local' => [
            'driver' => 'local',
            'root' => storage_path('app/private'),
            'serve' => false,
            'throw' => false,
        ],
    ],

];
