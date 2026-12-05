"""汇总 Aura request_metrics 数值日志；不导出其他日志行或原始请求。"""

import argparse
import json
import math
from collections import Counter
from pathlib import Path


NUMBERS = (
    "first_received_text_ms", "last_response_finished_ms", "auth_retries", "compatibility_retries",
    "usage_attempts", "usage_complete_attempts", "usage_missing_attempts",
    "reported_input_tokens", "reported_output_tokens", "reported_cached_input_tokens",
    "reported_cache_creation_input_tokens", "reported_reasoning_tokens",
    "elapsed_ms", "first_final_text_ms", "http_attempts", "request_body_bytes",
    "max_request_body_bytes", "tool_schema_bytes", "max_tool_schema_bytes", "max_tools",
    "http_errors", "http_header_ms_total", "http_elapsed_ms_total", "tool_elapsed_ms_total",
    "tools_complete", "tools_waiting", "tools_failed", "tools_unknown", "rejected_calls", "ordinary_rounds", "playlist_cards",
)
PROTOCOLS = {"chat_completions", "responses", "anthropic"}
OUTCOMES = {"returned", "failed", "cancelled"}


def percentile(values, fraction):
    ordered = sorted(values)
    return ordered[max(0, math.ceil(len(ordered) * fraction) - 1)] if ordered else None


def summarize(lines):
    rows = []
    invalid = 0
    for line in lines:
        marker = "[Aura] request_metrics "
        if marker not in line:
            continue
        try:
            obj = json.loads(line.split(marker, 1)[1])
            if obj.get("schema_version") != 1 or obj.get("protocol") not in PROTOCOLS or obj.get("outcome") not in OUTCOMES:
                raise ValueError("unsupported record")
            row = {"protocol": obj["protocol"], "outcome": obj["outcome"]}
            for key in NUMBERS:
                value = obj.get(key)
                if value is not None and (type(value) is not int or value < 0):
                    raise ValueError("invalid numeric value")
                row[key] = value
            rows.append(row)
        except (ValueError, TypeError, AttributeError):
            invalid += 1
    groups = {}
    for protocol in sorted(PROTOCOLS):
        selected = [row for row in rows if row["protocol"] == protocol]
        if not selected:
            continue
        groups[protocol] = {
            "requests": len(selected),
            "outcomes": dict(Counter(row["outcome"] for row in selected)),
            "numeric_summary": {
                key: {
                    "samples": len(values), "sum": sum(values),
                    "p50": percentile(values, 0.5), "p95": percentile(values, 0.95),
                }
                for key in NUMBERS
                for values in [[row[key] for row in selected if row[key] is not None]]
            },
        }
    return {"requests": len(rows), "invalid_metric_records": invalid, "protocols": groups,
            "task_success_rate": None, "note": "返回回复、工具执行成功及待确认均不能证明用户任务完成；任务成功率需独立验收。正文提交耗时包含曲库准备、工具调用与整轮缓冲；首次接收文本另列。reported token 是服务端已报告的分项累计，缺失不记零；缓存和推理明细不能与总量重复相加，需结合 usage 缺失与完整次数判断。HTTP 耗时包含传输、服务端等待与流读取。"}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("log", type=Path, help="包含 request_metrics 的 SPW 日志或仅数值诊断文本")
    args = parser.parse_args()
    with args.log.open(encoding="utf-8-sig", errors="replace") as stream:
        result = summarize(stream)
    print(json.dumps(result, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
