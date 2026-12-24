package com.eugenebednik.odyssey.services

import android.content.Context
import com.eugenebednik.odyssey.core.DayStore
import com.eugenebednik.odyssey.core.FileDayStore
import java.io.File

/**
 * The day somebody is putting together, kept on this phone only: one private file, named after its
 * entry in the privacy policy's storage table. In `noBackupFilesDir`, which Android leaves out of
 * every backup and of the move to a new phone, whatever the backup rules say.
 */
fun dayFile(context: Context): DayStore = FileDayStore(File(context.noBackupFilesDir, "odyssey.day"))
