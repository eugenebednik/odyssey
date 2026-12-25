<?php

namespace App\Domain;

/** What somebody can say is wrong with a person or a day in a group trip. A list, so that no words have to be read or kept. */
enum ReportReason: string
{
    case Unkind = 'unkind';
    case Offensive = 'offensive';
    case Stranger = 'stranger';
    case Other = 'other';
}
