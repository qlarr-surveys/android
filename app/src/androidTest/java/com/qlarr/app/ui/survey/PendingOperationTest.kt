package com.qlarr.app.ui.survey

import android.net.Uri
import android.os.Parcel
import androidx.core.os.ParcelCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PendingOperationTest {
    private fun roundTrip(operation: PendingOperation): PendingOperation {
        val parcel = Parcel.obtain()
        try {
            parcel.writeParcelable(operation, 0)
            parcel.setDataPosition(0)
            return ParcelCompat.readParcelable(
                parcel,
                PendingOperation::class.java.classLoader,
                PendingOperation::class.java,
            )!!
        } finally {
            parcel.recycle()
        }
    }

    @Test
    fun allFieldsSurviveParcelling() {
        val original =
            PendingOperation(
                key = "Q1_photo",
                maxSizeKb = 2048,
                acceptedTypes = "image/jpeg,image/png",
                captureUri = Uri.parse("content://com.qlarr.app.fileprovider/responses/abc.jpg"),
                restored = true,
            )
        assertEquals(original, roundTrip(original))
    }

    @Test
    fun nullableFieldsSurviveParcelling() {
        val restored = roundTrip(PendingOperation(key = "Q2_barcode"))
        assertEquals("Q2_barcode", restored.key)
        assertEquals(null, restored.maxSizeKb)
        assertEquals(null, restored.acceptedTypes)
        assertEquals(null, restored.captureUri)
    }
}
