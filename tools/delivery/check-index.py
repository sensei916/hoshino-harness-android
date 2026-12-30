#!/usr/bin/env python3
"""Trace owner checks to actual test output, not to the mere presence of a source file."""
from pathlib import Path
import argparse
import json
import re

from evidence import ROOT, RECORD, save, digest

SPEC = "7c18cba2e8e7f2877a057b94843c8e6895ba3d2e0162ade434cd2ccbe1c60755"
APP = "app/src/main/java/app/hoshino/harness/"
TARGET = "Hoshino-Harness-M4-Checks.md"


def require(test, message):
    if not test:
        raise ValueError(message)


def read(path):
    return json.loads(path.read_text())


def build(data, evidence, root, candidate=False):
    lines = []
    rows = []
    refs = {}
    suite = data["node"]["suite"]["file"]
    focused = data["node"]["requested13"]["file"]
    arm = data["node"]["armCodex"]["file"]
    app = data["jvm"]["app"]["file"]
    core = data["jvm"]["core"]["file"]

    def fresh(name):
        if name not in refs:
            path = evidence / name
            refs[name] = digest(path)
        return evidence / name

    def test(log, prefix):
        found = [(n, value) for n, value in enumerate(fresh(log).read_text().splitlines(), 1)
                 if value.startswith("✔ "+prefix)]
        require(len(found) == 1, "Check the source test for "+prefix)
        n, value = found[0]
        return dict(file=log, line=n, test=re.sub(r" \([\d.]+ms\)$","",value), passed=True)

    def junit(log, suffix):
        report = read(fresh(log))
        match = [s for s in report["suites"] if s["suite"].split(".")[-1] == suffix]
        require(len(match) == 1, "Check JUnit class "+suffix)
        row = match[0]
        require(row["tests"] and not (row["failed"] or row["errors"] or row["skipped"]), suffix)
        return dict(file=log, count=row["tests"], suite=row["suite"], passed=True)

    def add(anchor, title, observation, boundary, sources, observed):
        hashes = {}
        for source in sources:
            path = root/source
            require(path.is_file() and not path.is_symlink(), source)
            hashes[source] = digest(path)
        require(observed, title)
        proof = []
        for e in observed:
            if "line" in e:
                proof.append(e["file"]+"#L"+str(e["line"]))
            else:
                proof.append(e["file"]+" · "+e["suite"].split(".")[-1])
        rows.append(dict(sectionLine=anchor, title=title, observation=observation,
                         limitations=boundary, sourceSha256=hashes, samples=observed))
        lines.extend(["", "## "+title, "", observation, "", "**核验范围**　"+boundary,
                      "", "可查记录　"+"、".join("«"+x+"»" for x in proof), "",
                      "源码入口　"+"、".join("«"+s+"»" for s in sources)])

    add(139, "01　双核和本机网关",
        "用官方 ARM64 CLI 跑通 Responses 原生通路、协议转换、MCP 工具调用和回到 DSH 的会话。",
        "使用 QEMU 和本机模拟的上游服务。未使用真实付费账号，不代表所有模型均已联网测试。",
        ["plugins/hoshino-codex-native/bootstrap.ts","plugins/hoshino-codex-native/responses-gateway.ts",
         "node-host/src/codex-native-mcp.ts"],
        [test(arm,p) for p in ["official Codex 0.180.0 v2 → native","official Codex 0.180.0 v2 → pi-ai","Android handshake"]])
    add(226, "02　上游迁移和运行时",
        "应用测试解包 ARM64 内核，核对原始档案与随包运行时。版本号以实际锁文件为准。",
        "发行包的 Cordis 依赖为 4.3 系列。JVM 解包成功不能代替手机 PRoot 冷启动。",
        ["node-host/package-lock.json","plugins/hoshino-workflows/index.ts","plugins/android-api/index.ts"],
        [junit(core,"M4ReleaseArchiveTest"),junit(core,"KernelStartupTest")])
    add(239, "03　审批选项和跨应用操作",
        "检查无审批配置、外部文本隔离相关逻辑、宏字节码和录制范围。",
        "Android 权限仍由系统控制。三屏并发、熄屏续跑和音量键 50 毫秒急停待真机验证。",
        ["plugins/hoshino-m2/approval.ts",APP+"phone/VirtualDisplayPool.kt",APP+"phone/HardwareKillSwitch.kt"],
        [test(focused,"no-approval config"),test(focused,"direct routes and replay"),junit(app,"ApprovalModeTest")])
    add(256, "04　单步时延",
        "在 JVM 中运行实际宏解码、目标修复和等待逻辑。在桌面 Chromium 中核对点击、帧和无障碍树。",
        "Linux 与 JVM 数据不能外推到手机。各轮结果见 benchmarks 目录，保留超出目标的轮次。",
        [APP+"phone/AdaptiveChangeWait.kt",APP+"phone/DeltaTreeEngine.kt","node-host/bench/cdp-step.mjs"],
        [junit(app,"M4StepBenchmarkTest"),junit(app,"M4PhoneTest"),test(focused,"each JPEG matches")])
    add(266, "05　建模、剪辑、浏览器和后端",
        "导出并检验 GLB，多段剪辑并测量音画，运行三视口触控，启动临时服务并清理进程树。",
        "桌面和手机使用不同引擎。真实 WebView 延迟和 4K 硬件编码均未在目标设备上验证。",
        ["plugins/hoshino-studio-3d/mesh.py","plugins/hoshino-studio-media/cut-compose.ts",
         APP+"browser/OffscreenCdpHost.kt","plugins/hoshino-backend-debug/runner.ts"],
        [test(focused,p) for p in ["Sculta WASM","real frame ranges","three viewports","isolated app lifecycle"]])
    add(279, "06　八类交付核验",
        "网页、接口、脚本、Android、三维、媒体、跨应用、研究使用分项证据。测试覆盖空证据拒绝、文件修订失效和审查重开。",
        "验证机制通过相应用例，不代表任意交付的八类结果自动通过。没有真实终态证据的设备任务不能认定成功。",
        ["plugins/hoshino-delivery-gate/engine.ts","plugins/hoshino-delivery-gate/validators.ts"],
        [test(focused,p) for p in ["8 domains","a real mesh turntable","a host-observed P1"]])
    families = ["deepseek","qwen","glm","minimax","openrouter","ollama","claude","google"]
    add(310, "07　模型、多账号切换和上下文",
        "针对八类模型配置本机模拟协议路径，检查多模态输入、工具结构、流事件和额度异常。切换前检查来源与响应提交状态。",
        "模拟 429 和限额响应不消耗真实额度。已提交的写操作不自动重放。固定输入节省比例不能当作账单降幅。",
        ["plugins/hoshino-quota-router/failover.ts","plugins/hoshino-code-intel/daemon.ts",
         "plugins/hoshino-token-diet/rtk.ts","plugins/hoshino-context/cache-guard.ts"],
        [test(suite,x+" · multimodal input") for x in families]+
        [test(focused,"429 / 5h"),test(focused,"same-family switch"),test(suite,"incremental DB"),
         test(focused,"pipe redacts"),test(suite,"pinned user requirement")])
    add(322, "08　宏、撤回、分支、交接与微工具",
        "验证宏、历史切点、独立 Git 工作树、写入冲突、接手包和持久化原生卡片。",
        "文字或图片从系统选字与分享入口进入。粘贴由用户触发。未测所有应用的回填支持与 5 MB 内存目标。",
        ["plugins/hoshino-unified/time-travel.ts","plugins/hoshino-outcome/capsule.ts",
         "plugins/hoshino-intelligent-ui/native-v2.ts",APP+"ui/phone/AmbientRadarOverlay.kt"],
        [test(focused,p) for p in ["macro bytecode","restore two independent","real disjoint Git","capsule is a verified"]]+
        [junit(app,"LiveSurfaceEntryTest")])
    checks = [test(focused,"TLS certificate pin"),test(focused,"paired Blender"),junit(app,"BundledChatEntryTest"),
              junit(app,"M4PreviewScreenshots")]
    if not candidate:
        checks.append(junit(app,"ChatJvmContractTest"))
    add(337, "09　电脑节点和手机界面",
        "本机网络配对、差量传输与 Blender 渲染有独立用例。应用从聊天页经过控制台进入额度页并返回，检查草稿保留。",
        "节点测试使用本机隔离进程。尚未跨两台物理设备验证。Roborazzi 截图不测刷新率。",
        ["plugins/hoshino-mesh/transport.ts","plugins/hoshino-mesh/cas-sync.ts",
         APP+"ui/chat/DualCoreBadge.kt",APP+"ui/workbench/DeliveryHudScreen.kt"],checks)
    overview=["# 星野 Harness M4 · 规格与证据索引","",
              "本表选择能从日志或 JUnit 明细查到的用例，按原规格九个模块归类。每组同时列出验证范围与留空项。","",
              "接手包内的源码从 «harness/» 开始。记录从 «dist/checks/evidence/» 开始。«#L» 后是日志行号。",
              "", "提交 «"+data["commit"]+"»。本轮完整记录在 «VERIFICATION.json»。"]
    footer=["", "## 10　安装与影片", "",
            "安装包记录在 «dist/checks/» 下的 «apk-coexist/»、«apk-normal/» 和 «apk-fast/»。先看 «manifest-comparison.json» 与证书指纹。",
            "", "影片逐帧核验结果见 «dist/delivery/promo-verification.json»。两个九宫格使用不同构图，字幕为同一时间轴。"]
    doc="\n".join(overview+lines+footer).replace("«",chr(96)).replace("»",chr(96))+"\n"
    return dict(specSha256=SPEC, commit=data["commit"],references=refs,modules=rows),doc


def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("--report",type=Path,default=ROOT/"dist/delivery/VERIFICATION.json")
    p.add_argument("--evidence",type=Path,default=RECORD)
    p.add_argument("--preview",type=Path)
    args=p.parse_args()
    data=read(args.report)
    if not args.preview:
        require(data["status"]=="PARTIAL" and data["video"]["pass"],"Final receipts required")
    result,text=build(data,args.evidence,ROOT,bool(args.preview))
    folder=args.preview or args.evidence
    folder.mkdir(parents=True,exist_ok=True)
    save(folder/"check-index.json",result)
    (folder/"check-index.txt").write_text(text)
    if not args.preview:
        (args.report.parent/TARGET).write_text(text)
        data["checkIndex"] = dict(file="check-index.json",sha256=digest(folder/"check-index.json"),
            modules=len(result["modules"]),references=sum(len(s["samples"]) for s in result["modules"]),
            text="check-index.txt",textSha256=digest(folder/"check-index.txt"),scope="Representative records, not total test counts.")
        save(args.report,data)
    print(len(result["modules"]), "sections", sum(len(s["samples"]) for s in result["modules"]), "references")


if __name__=="__main__":
    main()
