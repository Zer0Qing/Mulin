"""Exercise one process-death scenario on a dedicated device with clean debug APKs installed."""

import argparse
import re
import subprocess
import tempfile
import time
import uuid

PACKAGE = "io.zer0.muse"
RUNNER = PACKAGE + ".test/androidx.test.runner.AndroidJUnitRunner"


def run(serial, scenario):
    fixture = str(uuid.uuid4())
    if scenario == "composer":
        test = PACKAGE + ".ui.chat.ComposerQueueProcessDeviceTest"
        prepare = verify = "restoresQueuedContentAndNewDraftAfterProcessDeath"
        phase = "composerQueuePhase"
        seed = "seed"
        extra = ["-e", "composerQueueFixture", fixture, "-e", "composerQueueHold", "true"]
        marker = f"files/composer-queue-process-{fixture}.ready"
    elif scenario == "plugin":
        test = PACKAGE + ".data.plugin.market.PluginApprovalRestartDeviceTest"
        prepare = "openApprovalAndWaitForProcessStop"
        verify = "restartRestoresApprovalRejectsReplacedBytesAndInstallsOnlyOnce"
        phase = "pluginApprovalRestartPhase"
        seed = "prepare"
        extra = ["-e", "pluginApprovalRestartFixture", fixture]
        marker = f"files/plugin-approval-restart-{fixture}/ready-pid"
    else:
        test = PACKAGE + ".ui.chat.RegeneratedReplyProcessRecoveryDeviceTest"
        prepare = "writeDurableFixturesThenWaitForForceStop"
        verify = "reopensOldReplyAndRestoresPartialDraft"
        phase = None
        seed = "prepare"
        extra = ["-e", "regenerationRecoveryFixture", fixture]
        marker = f"files/regeneration-{fixture}.ready"

    shell = ["adb", "-s", serial, "shell"]

    def instrument(method, stage):
        arguments = ["-e", phase, stage] if phase else []
        return shell + ["am", "instrument", "-w", "-r", "-e", "class", f"{test}#{method}",
                        *arguments, *extra, RUNNER]

    def probe(*args):
        return subprocess.run(shell + list(args), capture_output=True, timeout=10, check=False)

    # The host must observe the specific live process before interrupting the waiting test.
    with tempfile.TemporaryFile() as log:
        process = subprocess.Popen(instrument(prepare, seed), stdout=log, stderr=subprocess.STDOUT)
        try:
            deadline = time.monotonic() + 90
            while process.poll() is None and time.monotonic() < deadline:
                ready = probe("run-as", PACKAGE, "cat", marker)
                pid = ready.stdout.strip()
                if ready.returncode == 0 and pid.isdigit():
                    live = probe("pidof", PACKAGE)
                    if live.returncode == 0 and pid in live.stdout.split() and process.poll() is None:
                        break
                time.sleep(0.25)
            else:
                log.seek(0)
                raise RuntimeError(f"{scenario} did not reach a live ready state\n" +
                                   log.read().decode(errors="replace"))

            subprocess.run(shell + ["am", "force-stop", PACKAGE], timeout=15, check=True)
            process.wait(timeout=20)
            stopped = probe("pidof", PACKAGE)
            if stopped.returncode != 1 or stopped.stdout.strip():
                raise RuntimeError("Target process did not stop cleanly")
        finally:
            if process.poll() is None:
                process.kill()
                process.wait()

    if scenario == "regeneration":
        extra += ["-e", "regenerationPreviousPid", pid.decode("ascii")]
    result = subprocess.run(instrument(verify, "verify"), capture_output=True, timeout=150)
    output = result.stdout.decode(errors="replace")
    print(output)
    statuses = re.findall(r"(?m)^INSTRUMENTATION_STATUS_CODE:\s*(-?\d+)", output)
    if (result.returncode or statuses != ["1", "0"] or
            not re.search(r"(?m)^INSTRUMENTATION_CODE:\s*-1\s*$", output)):
        raise RuntimeError(f"{scenario} verification failed or skipped")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True, help="Dedicated test device only. This test force-stops the debug app.")
    parser.add_argument("--case", choices=("composer", "plugin", "regeneration"), required=True)
    args = parser.parse_args()
    run(args.serial, args.case)
