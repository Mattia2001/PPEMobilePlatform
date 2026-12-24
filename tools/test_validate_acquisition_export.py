import copy
import unittest
from validate_acquisition_export import validate


class ExportValidatorTest(unittest.TestCase):
    def setUp(self):
        self.metadata = {"schemaVersion": 2, "startTime": 0, "finishTime": 1000,
            "configuration": {"executionTarget": "REMOTE", "localModel": None,
                "localExecutionEnabled": False, "localAcceleration": None,
                "remoteModelSha256": "a" * 64, "remoteModelId": "test", "remoteModelVersion": "1"}}
        self.summary = {"schemaVersion": 2, "attemptedFrames": 1, "successfulFrames": 0,
            "failedFrames": 1, "timeoutFrames": 1, "cancelledFrames": 0, "offloadedFrames": 0,
            "outcomes": {"SUCCESS": 0, "ERROR": 0, "TIMEOUT": 1, "CANCELLED": 0},
            "averageLatency": None, "averageFps": 0, "totalUplinkData": 0, "totalDownlinkData": 0}
        self.frames = [{"schemaVersion": 2, "frameId": "frame_000000", "timestampGeneration": 1,
            "outcome": "TIMEOUT", "attemptDurationMs": 500, "attemptCompletedTimestampMs": 501,
            "failure": {"code": "SOCKET_TIMEOUT", "stage": "RESPONSE"}, "detectionResult": None,
            "remoteInference": None, "inferenceTime": None, "displayTime": None,
            "metricsSnapshot": {"networkStatus": {"uploadedBytes": None, "downloadedBytes": None}}}]

    def test_all_failed_session_is_valid_without_fake_latency(self):
        self.assertTrue(validate(self.metadata, self.summary, self.frames)["valid"])

    def test_missing_attempt_and_success_only_summary_are_rejected(self):
        frames = copy.deepcopy(self.frames)
        frames[0]["frameId"] = "frame_000001"
        summary = dict(self.summary, failedFrames=0)
        report = validate(self.metadata, summary, frames)
        self.assertFalse(report["valid"])
        self.assertTrue(any("frameId" in error for error in report["errors"]))
        self.assertTrue(any("failedFrames" in error for error in report["errors"]))

    def test_empty_detection_is_not_a_valid_failure(self):
        frames = copy.deepcopy(self.frames)
        frames[0]["detectionResult"] = {"persons": []}
        self.assertFalse(validate(self.metadata, self.summary, frames)["valid"])

    def test_schema_three_rejects_inconsistent_monotonic_trace(self):
        metadata, summary, frames = copy.deepcopy((self.metadata, self.summary, self.frames))
        metadata["schemaVersion"] = summary["schemaVersion"] = frames[0]["schemaVersion"] = 3
        frames[0]["timingTrace"] = {
            "clock": "android.os.SystemClock.elapsedRealtimeNanos",
            "sensorTimestampClock": "UNVERIFIED_CAMERA_TIMEBASE",
            "sensorTimestampNs": 123,
            "analyzerArrivalElapsedNs": 100,
            "milestonesElapsedNs": {"ADMITTED": 200, "HTTP_START": 250, "TERMINAL": 300},
            "stageDurationsMs": {"httpRequestResponse": None},
        }
        self.assertTrue(validate(metadata, summary, frames)["valid"])
        frames[0]["timingTrace"]["milestonesElapsedNs"]["HTTP_START"] = 350
        report = validate(metadata, summary, frames)
        self.assertFalse(report["valid"])
        self.assertTrue(any("HTTP_START" in error for error in report["errors"]))

    def test_schema_four_observed_skips_are_bounded_by_camera_callbacks(self):
        metadata, summary, frames = copy.deepcopy((self.metadata, self.summary, self.frames))
        metadata["schemaVersion"] = summary["schemaVersion"] = frames[0]["schemaVersion"] = 4
        metadata["recoveryState"] = "COMPLETE"
        summary.update(analyzerCallbacks=2, rateLimitedCallbacks=1,
                       remoteInFlightCallbacks=0, otherPreAdmissionCallbacks=0, cameraXInternalDrops=None)
        frames[0]["timingTrace"] = {
            "clock": "android.os.SystemClock.elapsedRealtimeNanos",
            "sensorTimestampClock": "UNVERIFIED_CAMERA_TIMEBASE",
            "milestonesElapsedNs": {"ADMITTED": 100, "TERMINAL": 200},
            "stageDurationsMs": {},
        }
        self.assertTrue(validate(metadata, summary, frames)["valid"])
        summary["remoteInFlightCallbacks"] = 2
        self.assertFalse(validate(metadata, summary, frames)["valid"])

    def test_recovered_partial_keeps_gaps_and_unknown_fps(self):
        metadata, summary, frames = copy.deepcopy((self.metadata, self.summary, self.frames))
        metadata.update(schemaVersion=4, recoveryState="PARTIAL_PROCESS_TERMINATED", finishTime=None)
        summary.update(schemaVersion=4, averageFps=None, analyzerCallbacks=None,
                       rateLimitedCallbacks=None, remoteInFlightCallbacks=None,
                       otherPreAdmissionCallbacks=None, cameraXInternalDrops=None)
        frames[0].update(schemaVersion=4, frameId="frame_000004", timingTrace={
            "clock": "android.os.SystemClock.elapsedRealtimeNanos",
            "sensorTimestampClock": "UNVERIFIED_CAMERA_TIMEBASE",
            "milestonesElapsedNs": {"ADMITTED": 100, "TERMINAL": 200},
            "stageDurationsMs": {},
        })
        self.assertTrue(validate(metadata, summary, frames)["valid"])

    def test_schema_seven_keeps_signed_battery_current_and_explicit_missingness(self):
        metadata, summary, frames = copy.deepcopy((self.metadata, self.summary, self.frames))
        metadata.update(schemaVersion=7, recoveryState="PARTIAL_PROCESS_TERMINATED", finishTime=None)
        summary.update(schemaVersion=7, averageFps=None, analyzerCallbacks=None,
                       rateLimitedCallbacks=None, remoteInFlightCallbacks=None,
                       otherPreAdmissionCallbacks=None, cameraXInternalDrops=None)
        frames[0].update(schemaVersion=7, timingTrace={
            "clock": "android.os.SystemClock.elapsedRealtimeNanos",
            "sensorTimestampClock": "UNVERIFIED_CAMERA_TIMEBASE",
            "milestonesElapsedNs": {"ADMITTED": 100, "TERMINAL": 200},
            "stageDurationsMs": {},
        })
        frames[0]["metricsSnapshot"].update(sampleElapsedRealtimeMs=1234,
            batteryCurrentNowMicroAmps=-196000, batteryCurrentAverageMicroAmps=None,
            batteryChargeCounterMicroAmpHours=5925000, batteryVoltageMilliVolts=4509,
            batteryStatus=3, batteryPlugged=0)
        self.assertTrue(validate(metadata, summary, frames)["valid"])
        del frames[0]["metricsSnapshot"]["batteryPlugged"]
        self.assertFalse(validate(metadata, summary, frames)["valid"])

    def test_schema_eight_requires_independent_battery_stream(self):
        metadata, summary, frames = copy.deepcopy((self.metadata, self.summary, self.frames))
        metadata.update(schemaVersion=8, recoveryState="PARTIAL_PROCESS_TERMINATED", finishTime=None)
        summary.update(schemaVersion=8, averageFps=None, analyzerCallbacks=None,
                       rateLimitedCallbacks=None, remoteInFlightCallbacks=None,
                       otherPreAdmissionCallbacks=None, cameraXInternalDrops=None)
        frames[0].update(schemaVersion=8, timingTrace={
            "clock": "android.os.SystemClock.elapsedRealtimeNanos",
            "sensorTimestampClock": "UNVERIFIED_CAMERA_TIMEBASE",
            "milestonesElapsedNs": {"ADMITTED": 100, "TERMINAL": 200},
            "stageDurationsMs": {},
        })
        frames[0]["metricsSnapshot"].update(sampleElapsedRealtimeMs=110,
            batteryCurrentNowMicroAmps=-196000, batteryCurrentAverageMicroAmps=None,
            batteryChargeCounterMicroAmpHours=5925000, batteryVoltageMilliVolts=4509,
            batteryStatus=3, batteryPlugged=0)
        battery = dict(schemaVersion=8, sampleTimestampMs=1000, sampleElapsedRealtimeMs=100,
            batteryCurrentNowMicroAmps=-196000, batteryCurrentAverageMicroAmps=None,
            batteryChargeCounterMicroAmpHours=5925000, batteryVoltageMilliVolts=4509,
            batteryStatus=3, batteryPlugged=0)
        self.assertFalse(validate(metadata, summary, frames)["valid"])
        self.assertTrue(validate(metadata, summary, frames, [battery])["valid"])
        duplicate = dict(battery, sampleElapsedRealtimeMs=99)
        self.assertFalse(validate(metadata, summary, frames, [battery, duplicate])["valid"])

    def test_schema_five_requires_complete_local_preprocessing_breakdown(self):
        metadata, summary, frames = copy.deepcopy((self.metadata, self.summary, self.frames))
        metadata.update(schemaVersion=5, recoveryState="COMPLETE",
                        configuration={"executionTarget": "LOCAL", "localModel": "test"})
        summary.update(schemaVersion=5, successfulFrames=1, failedFrames=0, timeoutFrames=0,
                       outcomes={"SUCCESS": 1, "ERROR": 0, "TIMEOUT": 0, "CANCELLED": 0},
                       averageLatency=1, averageFps=1, analyzerCallbacks=1,
                       rateLimitedCallbacks=0, remoteInFlightCallbacks=0,
                       otherPreAdmissionCallbacks=0, cameraXInternalDrops=None)
        frames[0].update(schemaVersion=5, outcome="SUCCESS", processingSegment="LOCAL",
                         inferenceTime=1, displayTime=1000, failure=None,
                         detectionResult={"persons": []},
                         metricsSnapshot={"networkStatus": {"uploadedBytes": 0, "downloadedBytes": 0}},
                         timingTrace={
                             "clock": "android.os.SystemClock.elapsedRealtimeNanos",
                             "sensorTimestampClock": "UNVERIFIED_CAMERA_TIMEBASE",
                             "milestonesElapsedNs": {"ADMITTED": 100, "PIPELINE_COMPLETE": 150,
                                                     "RESULT_PUBLISHED": 160, "TERMINAL": 200},
                             "stageDurationsMs": {"localPreprocess": 1.0,
                                                  "localBitmapConversion": 0.2,
                                                  "localRotation": 0.2,
                                                  "localLetterbox": 0.2,
                                                  "localPixelRead": 0.2,
                                                  "localTensorWrite": 0.2}})
        self.assertTrue(validate(metadata, summary, frames)["valid"])
        metadata["schemaVersion"] = summary["schemaVersion"] = frames[0]["schemaVersion"] = 6
        frames[0]["timingTrace"]["stageDurationsMs"]["localGeometryTransform"] = 0.4
        self.assertTrue(validate(metadata, summary, frames)["valid"])
        frames[0]["timingTrace"]["stageDurationsMs"]["localGeometryTransform"] = 0.5
        self.assertFalse(validate(metadata, summary, frames)["valid"])
        frames[0]["timingTrace"]["stageDurationsMs"]["localGeometryTransform"] = 0.4
        frames[0]["timingTrace"]["stageDurationsMs"]["localTensorWrite"] = None
        self.assertFalse(validate(metadata, summary, frames)["valid"])


if __name__ == "__main__":
    unittest.main()
