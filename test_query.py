def request():
    #!/usr/bin/env python3
    import sys
    import json
    import urllib.request
    import urllib.parse

# 1. Argument validation
    if len(sys.argv) < 2:
        print(f"Usage: {sys.argv[0]} \"<query>\" (optional)<page> (optional)<suggest (true/false)>")
        print(f"Example: {sys.argv[0]} 'boiling point \"water\"' 1 true")
        sys.exit(1)

# 2. Capture variables (fallback to empty if not provided)
    query = sys.argv[1]
    page = sys.argv[2] if len(sys.argv) > 2 else ""
    suggest = sys.argv[3] if len(sys.argv) > 3 else ""

# 3. Build URL parameters (equivalent to --data-urlencode)
    params = {"query": query}
    if page:
        params["page"] = page
    if suggest:
        params["suggest"] = suggest

    url_params = urllib.parse.urlencode(params)
    url = f"http://localhost:8080/v1/search?{url_params}"

# 4. HTTP request and JSON formatting
    try:
        with urllib.request.urlopen(url) as response:
            raw_data = response.read().decode("utf-8")
            json_data = json.loads(raw_data)
        
            print(json.dumps(json_data, indent=2, ensure_ascii=False))
    except Exception as e:
        print(f"Error performing request: {e}", file=sys.stderr)
        sys.exit(1)

if __name__ == "__main__":
    request()