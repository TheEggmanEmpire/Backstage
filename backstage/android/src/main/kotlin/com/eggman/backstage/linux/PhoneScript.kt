package com.eggman.backstage.linux

import java.security.MessageDigest

/** The program "phone" as it is installed in the container: bash alone, because a small Linux has no HTTP client. */
internal object PhoneScript {
    val digest: String by lazy { MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) } }

    val text = $$"""
#!/bin/bash
# Calls the phone functions of the Backstage agent. It works inside a command the agent runs, until its task ends.
# Text is handled byte by byte, so any encoding passes unchanged.
LC_ALL=C

die() { printf 'phone: %s\n' "$1" >&2; exit "${2:-2}"; }

usage() {
  cat <<'END'
phone list                     the functions this task has
phone help NAME                what a function does and its arguments
phone NAME key=value ...       call a function
phone NAME '{"key": "value"}'  call it with JSON arguments
phone NAME -                   read the JSON arguments from standard input
  --image FILE                 where to save a picture the function returns
The answer goes to standard output. The exit code is 1 when the function failed.
END
}

# Sets REPLY to $1 as a JSON string.
json() {
  local s=$1 bs='\' q='"' i c u
  s=${s//"$bs"/"$bs$bs"}
  s=${s//"$q"/"$bs$q"}
  if [[ $s == *[$'\001'-$'\037']* ]]; then
    for ((i = 1; i < 32; i++)); do
      printf -v u '%03o' "$i"
      printf -v c "\\$u"
      printf -v u '%su%04x' "$bs" "$i"
      s=${s//"$c"/"$u"}
    done
  fi
  REPLY="\"$s\""
}

# request METHOD PATH KIND BODY: sends it and reads the headers; the answer's body is left on descriptor 3.
request() {
  local line gone='The phone is not reachable. Phone commands work only inside a command the agent runs, until its task ends.'
  [[ ${BACKSTAGE_PHONE_PORT:-} =~ ^[0-9]+$ && ${BACKSTAGE_PHONE_TOKEN:-} =~ ^[0-9a-f]+$ ]] || die "$gone"
  ((${#4} <= 1000000)) || die 'The arguments are larger than 1 MB.'
  { exec 3<>"/dev/tcp/127.0.0.1/$BACKSTAGE_PHONE_PORT"; } 2>/dev/null || die "$gone"
  printf '%s /%s HTTP/1.1\r\nHost: 127.0.0.1\r\nAuthorization: Bearer %s\r\nX-Backstage-Arguments: %s\r\nContent-Length: %d\r\n\r\n%s' \
    "$1" "$2" "$BACKSTAGE_PHONE_TOKEN" "$3" "${#4}" "$4" >&3 2>/dev/null
  status='' result='' image='' length=''
  IFS= read -r line <&3 || die "$gone"
  status=${line#* }
  status=${status%% *}
  while IFS= read -r line <&3; do
    line=${line%$'\r'}
    [[ -n $line ]] || break
    case $line in
      'X-Backstage-Result: '*) result=${line#*: } ;;
      'X-Backstage-Image: '*) image=${line#*: } ;;
      'Content-Length: '*) length=${line#*: } ;;
    esac
  done
}

# Prints the answer; fails when the function did.
answer() {
  if [[ $status == 200 && $result == ok ]]; then cat <&3; else cat <&3 >&2; return 1; fi
}

name=${1:-help}
[[ $# -eq 0 ]] || shift
case $name in
  help | -h | --help)
    [[ $# -gt 0 ]] || { usage; exit 0; }
    [[ $1 =~ ^[A-Za-z0-9_.-]+$ ]] || die "\"$1\" is not a function name"
    request GET "help/$1" none ''
    answer
    exit
    ;;
  --token)
    # The command starts with a ticket that works once; this trades it for the token of the calls.
    request GET token none ''
    answer
    exit
    ;;
  list)
    request GET tools none ''
    answer
    exit
    ;;
esac
[[ $name =~ ^[A-Za-z0-9_.-]+$ ]] || die "\"$name\" is not a function name"

body='' kind='' out=''
while (($#)); do
  case $1 in
    --image)
      (($# > 1)) || die '--image needs a file name'
      out=$2
      shift
      ;;
    --image=*) out=${1#*=} ;;
    - | '{'*)
      [[ -z $kind ]] || die 'Use either key=value arguments or one JSON object.'
      kind=json
      if [[ $1 == - ]]; then body=$(cat; printf x); body=${body%x}; else body=$1; fi
      ;;
    *=*)
      [[ $kind != json ]] || die 'Use either key=value arguments or one JSON object.'
      [[ ${1%%=*} =~ ^[A-Za-z0-9_.-]+$ ]] || die "\"${1%%=*}\" is not an argument name"
      kind=text
      json "${1%%=*}"
      body+="${body:+,}$REPLY:"
      json "${1#*=}"
      body+=$REPLY
      ;;
    *) die "\"$1\" is not key=value. See: phone help $name" ;;
  esac
  shift
done
[[ $kind == json ]] || body="{$body}"

request POST "call/$name" "${kind:-text}" "$body"
failed=0
picture=$image
answer || failed=1
exec 3>&-
if [[ -n $picture ]]; then
  [[ -n $out ]] || out="${BACKSTAGE_WORKSPACE:-.}/phone-$name-$(date +%Y%m%d-%H%M%S)-$$.${picture##*.}"
  request GET "image/$picture" none ''
  [[ $status == 200 ]] || die 'The picture could not be fetched.' 1
  cat <&3 > "$out" || die "The picture could not be saved to $out" 1
  [[ $(wc -c < "$out") -eq $length ]] || die 'The picture is incomplete.' 1
  printf 'Image: %s\n' "$out"
fi
exit "$failed"
""".removePrefix("\n")
}
