#!/usr/bin/env python3
"""
AI Companion CLI Helper
A zero-dependency tool for AI agents to interact with the Android AI Companion HTTP server.
Default server: http://127.0.0.1:18790 (configurable via --url or AI_COMPANION_URL).
"""

import sys
import os
import json
import argparse
import urllib.request
import urllib.error
import urllib.parse

DEFAULT_BASE_URL = os.environ.get("AI_COMPANION_URL", "http://127.0.0.1:18790")

def make_request(base_url, endpoint, method="GET", data=None, raw_response=False, timeout=15):
    url = f"{base_url.rstrip('/')}/{endpoint.lstrip('/')}"
    headers = {}
    body = None

    if data is not None:
        body = json.dumps(data).encode("utf-8")
        headers["Content-Type"] = "application/json"

    req = urllib.request.Request(url, data=body, headers=headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            content = resp.read()
            if raw_response:
                return content
            try:
                return json.loads(content.decode("utf-8"))
            except json.JSONDecodeError:
                return {"success": True, "raw": content.decode("utf-8", errors="replace")}
    except urllib.error.HTTPError as e:
        err_body = e.read().decode("utf-8", errors="replace")
        try:
            return json.loads(err_body)
        except Exception:
            return {"success": False, "error": f"HTTP {e.code}: {e.reason}", "detail": err_body}
    except Exception as e:
        return {"success": False, "error": str(e)}

def parse_bounds(bounds_str):
    """Parses 'left,top,right,bottom' into center x, y and tuple."""
    try:
        parts = [int(p.strip()) for p in bounds_str.split(",")]
        if len(parts) == 4:
            left, top, right, bottom = parts
            center_x = (left + right) // 2
            center_y = (top + bottom) // 2
            return {"center_x": center_x, "center_y": center_y, "box": parts}
    except Exception:
        pass
    return None

def search_nodes(node, query, query_type="any"):
    """Recursively search for nodes matching text or viewId."""
    results = []
    text = node.get("text", "")
    desc = node.get("contentDescription", "")
    label = node.get("label", "")  # filter=interactive: text gathered from inside the node
    view_id = node.get("viewId", "")
    q = query.lower()

    matched = False
    if query_type in ("any", "text") and (q in text.lower() or q in desc.lower() or q in label.lower()):
        matched = True
    elif query_type in ("any", "id") and q in view_id.lower():
        matched = True

    if matched:
        b_info = parse_bounds(node.get("bounds", ""))
        results.append({
            "id": node.get("id"),  # use with the read's treeId for 'companion ui-set'
            "text": text,
            "contentDescription": desc,
            "label": label,
            "viewId": view_id,
            "className": node.get("className", ""),
            "bounds": node.get("bounds", ""),
            "clickable": node.get("clickable", False),
            "center": (b_info["center_x"], b_info["center_y"]) if b_info else None
        })

    for child in node.get("children", []):
        results.extend(search_nodes(child, query, query_type))
    return results

AFTER_CHOICES = ["ui", "parse", "screenshot", "none"]

def add_after_args(p):
    """Every action runs through POST /batch, which ends with a look at the screen it left."""
    p.add_argument("--after", choices=AFTER_CHOICES, default="ui",
                   help="What the phone sends back after the action: ui (default, the interactive tree), "
                        "parse (-parse APK), screenshot (base64 JPEG) or none")
    p.add_argument("--all", action="store_true", help="With --after ui: the full tree instead of interactive nodes")

def run_steps(base_url, steps, args):
    """Sends steps to POST /batch, prints the answer and exits 1 when a step failed."""
    body = {"steps": steps, "after": getattr(args, "after", "ui")}
    if getattr(args, "all", False):
        body["filter"] = "all"
    # Parse steps, waits and settling add up, so allow a long timeout.
    res = make_request(base_url, "/batch", method="POST", data=body, timeout=120)
    print(json.dumps(res, indent=2))
    if not res.get("success"):
        sys.exit(1)
    return res

def main():
    parser = argparse.ArgumentParser(description="AI Companion Device Automation CLI")
    parser.add_argument("--url", default=DEFAULT_BASE_URL, help=f"Server base URL (default: {DEFAULT_BASE_URL})")

    subparsers = parser.add_subparsers(dest="command", required=True)

    # health
    subparsers.add_parser("health", help="Check companion health and service status")

    # device
    subparsers.add_parser("device", help="Get device screen resolution, model, and OS version")

    # ui
    ui_parser = subparsers.add_parser("ui", help="Dump or query the accessibility UI hierarchy")
    ui_parser.add_argument("filter", choices=["all", "interactive"], help="Required, no default. all = full tree incl. display-only nodes (text, images, health/progress bars); interactive = only nodes you can tap, type into, scroll, check or adjust")
    ui_parser.add_argument("prune", nargs="?", choices=["true", "false"], default=None, help="With 'all': prune empty container nodes (true/false, default: true)")
    ui_parser.add_argument("--find", help="Find node by text, description, label, or viewId")
    ui_parser.add_argument("--click", action="store_true", help="Click the first found match (a one-step batch: ui_click by its node id)")
    ui_parser.add_argument("--depth", type=int, default=50, help="Max tree depth (default: 50)")
    ui_parser.add_argument("--no-prune", action="store_true", help="With 'all': do not prune empty container nodes")

    # ui-set
    ui_set_parser = subparsers.add_parser("ui-set", help="Fill an editable node by its id from the latest 'ui' read (no tap, no keyboard)")
    ui_set_parser.add_argument("tree_id", metavar="treeId", help="treeId from the latest 'companion ui' output, e.g. u12")
    ui_set_parser.add_argument("node_id", metavar="id", type=int, help="Node id from that output")
    ui_set_parser.add_argument("text", help="Text to put in the field (\"\" clears it)")
    add_after_args(ui_set_parser)

    # tap
    tap_parser = subparsers.add_parser("tap", help="Tap screen coordinates (one-step batch)")
    tap_parser.add_argument("x", type=int, help="X coordinate")
    tap_parser.add_argument("y", type=int, help="Y coordinate")
    add_after_args(tap_parser)

    # longpress
    lp_parser = subparsers.add_parser("longpress", help="Long press at screen coordinates (one-step batch)")
    lp_parser.add_argument("x", type=int, help="X coordinate")
    lp_parser.add_argument("y", type=int, help="Y coordinate")
    lp_parser.add_argument("--duration", type=int, default=800, help="Duration in ms (default: 800)")
    add_after_args(lp_parser)

    # swipe
    swipe_parser = subparsers.add_parser("swipe", help="Perform a swipe gesture (one-step batch)")
    swipe_parser.add_argument("x1", type=int, help="Start X")
    swipe_parser.add_argument("y1", type=int, help="Start Y")
    swipe_parser.add_argument("x2", type=int, help="End X")
    swipe_parser.add_argument("y2", type=int, help="End Y")
    swipe_parser.add_argument("duration_pos", nargs="?", type=int, default=None, metavar="duration", help="Optional positional duration in ms")
    swipe_parser.add_argument("--duration", type=int, default=300, help="Duration in ms (default: 300)")
    add_after_args(swipe_parser)

    # scroll
    scroll_parser = subparsers.add_parser("scroll", help="Scroll the screen or a container (one-step batch)")
    scroll_parser.add_argument("direction", choices=["up", "down", "left", "right"], help="Scroll direction")
    scroll_parser.add_argument("view_id_pos", nargs="?", default=None, metavar="viewId", help="Optional target viewId container")
    scroll_parser.add_argument("--id", dest="view_id", help="Target viewId container to scroll")
    add_after_args(scroll_parser)

    # type
    type_parser = subparsers.add_parser("type", help="Type text into focused field or viewId (one-step batch)")
    type_parser.add_argument("text", help="Text to input")
    type_parser.add_argument("view_id_pos", nargs="?", default=None, metavar="viewId", help="Optional target viewId")
    type_parser.add_argument("--id", dest="view_id", help="Optional target viewId")
    type_parser.add_argument("--insert", action="store_true", help="Type at the cursor of the focused field and keep its text (Android 13+)")
    add_after_args(type_parser)

    # press
    press_parser = subparsers.add_parser("press", help="Press a navigation or hardware key (one-step batch)")
    press_parser.add_argument("key", help="back, home, recents, power, notifications, quick_settings, enter, or an editing key "
                              "(Android 13+): backspace, delete, left, right, up, down, tab, move_home, move_end, escape, "
                              "space, select_all, cut, copy, paste")
    press_parser.add_argument("--repeat", type=int, default=1, help="Press the key this many times (default 1; editing keys at most 200, other keys at most 10)")
    add_after_args(press_parser)

    # launch
    launch_parser = subparsers.add_parser("launch", help="Launch an app package or deep-link URI")
    launch_parser.add_argument("target", nargs="?", default=None, help="Package name (e.g. com.whatsapp) or deep-link URI")
    launch_parser.add_argument("--package", help="Target application package name")
    launch_parser.add_argument("--uri", help="Intent data URI / deep link")
    launch_parser.add_argument("--action", help="Android intent action (defaults to VIEW when --uri is given)")

    # packages
    pkg_parser = subparsers.add_parser("packages", help="List or search installed packages")
    pkg_parser.add_argument("query_pos", nargs="?", default=None, metavar="query", help="Optional package/app name query")
    pkg_parser.add_argument("--query", "-q", default=None, help="Package or app name query")
    pkg_parser.add_argument("--limit", type=int, default=100, help="Packages per page (default: 100, at most 500)")
    pkg_parser.add_argument("--offset", type=int, default=0, help="Skip this many matches (use nextOffset from the last page)")
    pkg_parser.add_argument("--launchable", action="store_true", help="Only apps with a home-screen icon")

    # screenshot
    ss_parser = subparsers.add_parser("screenshot", help="Capture a device screenshot")
    ss_parser.add_argument("output", nargs="?", default="screenshot.jpg", help="Output file path (default: screenshot.jpg)")
    ss_parser.add_argument("--format", choices=["jpeg", "png", "webp"], default="jpeg", help="Image format")
    ss_parser.add_argument("--quality", type=int, default=80, help="Quality 1-100 (default: 80)")

    # parse
    parse_parser = subparsers.add_parser("parse", help="Detect on-screen elements from pixels (on-device OmniParser V2)")
    parse_parser.add_argument("--find", help="Filter elements by OCR text (case-insensitive)")
    parse_parser.add_argument("--click", action="store_true", help="Tap the first match (requires --find; a one-step batch)")
    parse_parser.add_argument("--lines", action="store_true", help="Compact output: one 'id type \"text\" @x,y' line per element")

    # parse-tap
    parse_tap_parser = subparsers.add_parser("parse-tap", help="Tap an element by id from the latest parse (one-step batch)")
    parse_tap_parser.add_argument("parse_id", help="parseId from the latest parse, e.g. p41")
    parse_tap_parser.add_argument("id", type=int, help="Element id from that parse")
    add_after_args(parse_tap_parser)

    # batch
    batch_parser = subparsers.add_parser("batch", help="Run up to 8 actions in one call; the answer ends with the screen they left")
    batch_parser.add_argument("steps", help='JSON list of steps, e.g. \'[{"ui_click":{"text":"Search"}},{"type":"hi"},{"press":"enter"}]\', '
                              'or a whole body {"steps":[...],"after":"ui"}')
    add_after_args(batch_parser)
    batch_parser.add_argument("--settle", default=None,
                              help="Longest wait in ms for the screen to go quiet after each action (default 1000), or 'off'")
    batch_parser.add_argument("--no-parse", action="store_true", help=argparse.SUPPRESS)  # old name for --after none

    # notifications
    notif_parser = subparsers.add_parser("notifications", help="Read or manage notifications")
    notif_parser.add_argument("--dismiss", help="Notification key to dismiss")
    notif_parser.add_argument("--dismiss-all", action="store_true", help="Dismiss all clearable notifications")

    # clipboard
    clip_parser = subparsers.add_parser("clipboard", help="Get or set device clipboard")
    clip_parser.add_argument("text", nargs="?", help="Text to set. If omitted, gets clipboard")

    # sms
    sms_parser = subparsers.add_parser("sms", help="Read or send SMS")
    sms_parser.add_argument("limit_pos", nargs="?", type=int, default=None, metavar="limit", help="Optional positional limit")
    sms_parser.add_argument("--limit", type=int, default=25, help="Number of messages to read (default: 25)")
    sms_parser.add_argument("--send-to", help="Phone number to send SMS to")
    sms_parser.add_argument("--message", help="SMS text content")

    # contacts
    contacts_parser = subparsers.add_parser("contacts", help="Search device contacts")
    contacts_parser.add_argument("query_pos", nargs="?", default=None, metavar="query", help="Optional positional contact query")
    contacts_parser.add_argument("--query", "-q", default=None, help="Contact name query")
    contacts_parser.add_argument("--limit", type=int, default=50, help="Max contacts to return")

    # calls
    calls_parser = subparsers.add_parser("calls", help="Read call logs")
    calls_parser.add_argument("limit_pos", nargs="?", type=int, default=None, metavar="limit", help="Optional positional limit")
    calls_parser.add_argument("--limit", type=int, default=25, help="Max entries to return (default: 25)")

    # stop
    subparsers.add_parser("stop", help="Remotely stop the companion background service")

    args = parser.parse_args()
    base_url = args.url

    # Execute Command
    if args.command == "health":
        res = make_request(base_url, "/health")
        print(json.dumps(res, indent=2))

    elif args.command == "device":
        res = make_request(base_url, "/device")
        print(json.dumps(res, indent=2))

    elif args.command == "ui":
        prune = "false" if (args.no_prune or args.prune == "false") else "true"
        res = make_request(base_url, f"/ui?filter={args.filter}&depth={args.depth}&prune={prune}")
        if not res.get("success"):
            print(json.dumps(res, indent=2))
            sys.exit(1)

        tree = res.get("data", {})
        if args.find:
            matches = search_nodes(tree, args.find)
            for m in matches:
                m["treeId"] = tree.get("treeId")
            if not matches:
                print(json.dumps({"success": False, "found": 0, "message": f"No matches found for '{args.find}'"}, indent=2))
                sys.exit(1)
            output = {"success": True, "found": len(matches), "matches": matches}
            print(json.dumps(output, indent=2))

            if args.click:
                target = matches[0]
                click_res = make_request(base_url, "/batch", method="POST", timeout=120, data={
                    "steps": [{"ui_click": {"treeId": tree.get("treeId"), "id": target["id"]}}],
                    "after": "none"
                })
                if not click_res.get("success"):
                    print(json.dumps(click_res, indent=2))
                    sys.exit(1)
                print(f"Clicked node {target['id']} of {tree.get('treeId')}: True")
        else:
            print(json.dumps(tree, indent=2))

    elif args.command == "ui-set":
        run_steps(base_url, [{"ui_set": {"treeId": args.tree_id, "id": args.node_id, "text": args.text}}], args)

    elif args.command == "tap":
        run_steps(base_url, [{"tap": {"x": args.x, "y": args.y}}], args)

    elif args.command == "longpress":
        run_steps(base_url, [{"longpress": {"x": args.x, "y": args.y, "duration": args.duration}}], args)

    elif args.command == "swipe":
        duration = args.duration_pos if args.duration_pos is not None else args.duration
        run_steps(base_url, [{"swipe": {
            "x1": args.x1, "y1": args.y1, "x2": args.x2, "y2": args.y2, "duration": duration
        }}], args)

    elif args.command == "scroll":
        view_id = args.view_id or args.view_id_pos
        step = {"direction": args.direction}
        if view_id:
            step["viewId"] = view_id
        run_steps(base_url, [{"scroll": step}], args)

    elif args.command == "type":
        data = {"text": args.text}
        view_id = args.view_id or args.view_id_pos
        if view_id:
            data["viewId"] = view_id
        if args.insert:
            data["mode"] = "insert"
        run_steps(base_url, [{"type": data}], args)

    elif args.command == "press":
        data = {"key": args.key}
        if args.repeat != 1:
            data["repeat"] = args.repeat
        run_steps(base_url, [{"press": data}], args)

    elif args.command == "launch":
        pkg = args.package
        uri = args.uri
        action = args.action
        if args.target:
            if "://" in args.target:
                uri = uri or args.target
            else:
                pkg = pkg or args.target
        if uri and not action:
            action = "android.intent.action.VIEW"
        data = {}
        if pkg:
            data["package"] = pkg
        if action:
            data["action"] = action
        if uri:
            data["uri"] = uri
        if not data:
            launch_parser.error("Provide a package name, URI, or --action")
        res = make_request(base_url, "/intent", method="POST", data=data)
        print(json.dumps(res, indent=2))

    elif args.command == "packages":
        query = args.query if args.query is not None else (args.query_pos or "")
        q = urllib.parse.quote(query)
        launchable = "&launchable=true" if args.launchable else ""
        res = make_request(base_url, f"/packages?q={q}&offset={args.offset}&limit={args.limit}{launchable}")
        print(json.dumps(res, indent=2))

    elif args.command == "screenshot":
        endpoint = f"/screenshot?format={args.format}&quality={args.quality}"
        raw = make_request(base_url, endpoint, raw_response=True)
        if isinstance(raw, dict) and not raw.get("success", True):
            print(json.dumps(raw, indent=2))
            sys.exit(1)
        with open(args.output, "wb") as f:
            f.write(raw)
        print(f"Screenshot saved to {args.output} ({len(raw)} bytes)")

    elif args.command == "parse":
        if args.click and not args.find:
            parse_parser.error("--click requires --find")
        if args.lines and args.find:
            parse_parser.error("--lines cannot be combined with --find")
        # Inference takes seconds, longer on the first call while the model loads.
        if args.lines:
            res = make_request(base_url, "/parse?format=lines", timeout=120)
            if "raw" in res:
                print(res["raw"], end="")
            else:
                print(json.dumps(res, indent=2))
                sys.exit(1)
            return
        res = make_request(base_url, "/parse", timeout=120)
        if not res.get("success"):
            print(json.dumps(res, indent=2))
            sys.exit(1)
        if not args.find:
            print(json.dumps(res, indent=2))
            return
        query = args.find.lower()
        matches = [e for e in res["data"]["elements"] if query in e.get("text", "").lower()]
        if not matches:
            print(json.dumps({"success": False, "found": 0, "message": f"No matches found for '{args.find}'"}, indent=2))
            sys.exit(1)
        print(json.dumps({"success": True, "found": len(matches), "matches": matches}, indent=2))
        if args.click:
            parse_id = res["data"]["parseId"]
            target = matches[0]
            click_res = make_request(base_url, "/batch", method="POST", timeout=120, data={
                "steps": [{"tap": {"parseId": parse_id, "id": target["id"]}}], "after": "none"})
            if not click_res.get("success"):
                print(json.dumps(click_res, indent=2))
                sys.exit(1)
            cx, cy = target["center"]
            print(f"Clicked element {target['id']} of {parse_id} at ({cx}, {cy}): True")

    elif args.command == "parse-tap":
        run_steps(base_url, [{"tap": {"parseId": args.parse_id, "id": args.id}}], args)

    elif args.command == "batch":
        try:
            steps = json.loads(args.steps)
        except json.JSONDecodeError as e:
            print(json.dumps({"success": False, "error": f"steps is not valid JSON: {e}"}, indent=2))
            sys.exit(1)
        body = steps if isinstance(steps, dict) else {"steps": steps}
        if "after" not in body:
            body["after"] = "none" if args.no_parse else args.after
        if args.all and "filter" not in body:
            body["filter"] = "all"
        if args.settle is not None and "settle" not in body:
            if args.settle.lower() in ("off", "false", "0"):
                body["settle"] = False
            else:
                try:
                    body["settle"] = int(args.settle)
                except ValueError:
                    batch_parser.error("--settle takes milliseconds or 'off'")
        # Parse steps, waits and settling add up, so allow a long timeout.
        res = make_request(base_url, "/batch", method="POST", data=body, timeout=120)
        print(json.dumps(res, indent=2))
        if not res.get("success"):
            sys.exit(1)

    elif args.command == "notifications":
        if args.dismiss_all:
            res = make_request(base_url, "/notifications/dismiss/all", method="POST")
        elif args.dismiss:
            res = make_request(base_url, "/notifications/dismiss", method="POST", data={"key": args.dismiss})
        else:
            res = make_request(base_url, "/notifications")
        print(json.dumps(res, indent=2))

    elif args.command == "clipboard":
        if args.text is not None:
            res = make_request(base_url, "/clipboard", method="POST", data={"text": args.text})
        else:
            res = make_request(base_url, "/clipboard")
        print(json.dumps(res, indent=2))

    elif args.command == "sms":
        if args.send_to and args.message:
            res = make_request(base_url, "/sms/send", method="POST", data={"phone": args.send_to, "message": args.message})
        else:
            limit = args.limit_pos if args.limit_pos is not None else args.limit
            res = make_request(base_url, f"/sms?limit={limit}")
        print(json.dumps(res, indent=2))

    elif args.command == "contacts":
        query = args.query if args.query is not None else (args.query_pos or "")
        q = urllib.parse.quote(query)
        res = make_request(base_url, f"/contacts?q={q}&limit={args.limit}")
        print(json.dumps(res, indent=2))

    elif args.command == "calls":
        limit = args.limit_pos if args.limit_pos is not None else args.limit
        res = make_request(base_url, f"/calls?limit={limit}")
        print(json.dumps(res, indent=2))

    elif args.command == "stop":
        res = make_request(base_url, "/stop", method="POST")
        print(json.dumps(res, indent=2))

if __name__ == "__main__":
    main()
