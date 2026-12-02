package com.team4.bintime.timetable;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.team4.bintime.R;
import com.team4.bintime.data.recognition.RecognitionFailure;
import com.team4.bintime.data.recognition.RecognitionFailure.Reason;

import com.team4.bintime.data.repository.TimetableImageFailure;

import org.junit.Test;

import java.util.Collections;

/** [BT-026 P4] 인식 실패 문구: 서버가 이미지 문제로 거부(INVALID_INPUT)하면 이미지 확인 안내, 재시도는 서버 값. */
public class RecognitionMessagesTest {

    @Test
    public void invalidInput_hasImageMessage_notGeneric() {
        assertEquals(R.string.timetable_recognition_error_invalid_input, RecognitionMessages.of(Reason.INVALID_INPUT));
        assertEquals(R.string.timetable_recognition_error_internal, RecognitionMessages.of(Reason.INTERNAL));
    }

    @Test
    public void everyReasonHasMessage_andRetryFollowsServer() {
        for (Reason reason : Reason.values()) RecognitionMessages.of(reason);
        assertFalse(RecognitionMessages.showsRetry(RecognitionFailure.fromServer("INVALID_INPUT", null, null)));
        assertTrue(RecognitionMessages.showsRetry(RecognitionFailure.fromServer("INVALID_INPUT", true, null)));
        assertFalse(RecognitionMessages.showsRetry(RecognitionFailure.fromServer("AI_NOT_IMPLEMENTED", null, null)));
        assertTrue(RecognitionMessages.offersManualInput(RecognitionFailure.of(Reason.AI_NOT_IMPLEMENTED)));
    }

    private static TimetableUploadScreen screen(TimetableUploadState upload, RecognitionFailure failure) {
        return new TimetableUploadScreen(Collections.emptyList(), false, upload, false, failure, false);
    }

    @Test
    public void uploadFailure_offersManualInput_butNotWhileUploading() {
        TimetableImageFailure network = TimetableImageFailure.of(TimetableImageFailure.Code.NETWORK, null);
        assertTrue(RecognitionMessages.showsManualInput(screen(TimetableUploadState.failed(2, network), null)));
        assertTrue(RecognitionMessages.showsManualInput(
                screen(TimetableUploadState.idle(), RecognitionFailure.of(Reason.AI_TIMEOUT))));
        assertFalse(RecognitionMessages.showsManualInput(screen(TimetableUploadState.uploading(2, 50), null)));
        assertFalse(RecognitionMessages.showsManualInput(screen(TimetableUploadState.preparing(2), null)));
        assertFalse(RecognitionMessages.showsManualInput(screen(TimetableUploadState.idle(), null)));
    }
}
