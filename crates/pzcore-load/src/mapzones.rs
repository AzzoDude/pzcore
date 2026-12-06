use pzcore_abi::PZ_ERR_CAPACITY;
use std::fs;

pub fn parse_file(path: &str, out: *mut u8, capacity: u32) -> i32 {
    let text = match fs::read(path) {
        Ok(s) => s,
        Err(_) => return -1,
    };
    let mut buf: Vec<u8> = Vec::with_capacity(text.len() / 4 + 1024);
    buf.extend_from_slice(&0x504D5A31u32.to_le_bytes()); // PMZ1
    buf.extend_from_slice(&1u32.to_le_bytes());
    let count_pos = buf.len();
    buf.extend_from_slice(&0u32.to_le_bytes());

    let b = &text[..];
    let mut i: usize = 0;
    while i < b.len() && b[i] != b'=' { i += 1; }
    while i < b.len() && b[i] != b'{' { i += 1; }
    if i < b.len() { i += 1; }
    let mut count: u32 = 0;
    while i < b.len() {
        skip_ws(b, &mut i);
        if i >= b.len() { break; }
        match b[i] {
            b'}' => { i += 1; break; }
            b'{' => { if parse_record(b, &mut i, &mut buf) { count += 1; } }
            _ => { i += 1; }
        }
    }
    let cb = count.to_le_bytes();
    buf[count_pos..count_pos+4].copy_from_slice(&cb);

    let needed = buf.len() as i32;
    if out.is_null() || capacity == 0 { return needed; }
    if (capacity as usize) < buf.len() { return PZ_ERR_CAPACITY; }
    unsafe { std::ptr::copy_nonoverlapping(buf.as_ptr(), out, buf.len()); }
    needed
}

fn parse_record(b: &[u8], i: &mut usize, out: &mut Vec<u8>) -> bool {
    if *i < b.len() && b[*i] == b'{' { *i += 1; }
    let mut name: Vec<u8> = Vec::new();
    let mut typ: Vec<u8> = Vec::new();
    let mut geometry: Vec<u8> = Vec::new();
    let mut line_width: Vec<u8> = Vec::new();
    let mut x: i32=0; let mut y:i32=0; let mut z:i32=0; let mut w:i32=0; let mut h:i32=0;
    let mut props: Vec<(Vec<u8>, Val)> = Vec::new();
    let mut points: Vec<i32> = Vec::new();
    let mut has_line_width = false;

    while *i < b.len() {
        skip_ws(b, i);
        if *i >= b.len() { break; }
        match b[*i] {
            b'}' => { *i += 1; break; }
            b',' => { *i += 1; continue; }
            c if is_ident_start(c) => {
                let key = read_ident(b, i);
                skip_ws(b, i);
                if *i < b.len() && b[*i] == b'=' { *i += 1; }
                skip_ws(b, i);
                match key.as_slice() {
                    b"name" => { name = read_string_bytes(b, i); }
                    b"type" => { typ = read_string_bytes(b, i); }
                    b"x" => { x = read_int(b, i); }
                    b"y" => { y = read_int(b, i); }
                    b"z" => { z = read_int(b, i); }
                    b"width" => { w = read_int(b, i); }
                    b"height" => { h = read_int(b, i); }
                    b"geometry" => { geometry = read_string_bytes(b, i); }
                    b"lineWidth" => { line_width = read_value_as_string_bytes(b, i); has_line_width = !line_width.is_empty(); }
                    b"properties" => { props = read_map(b, i); }
                    b"points" => { points = read_points(b, i); }
                    _ => { skip_value(b, i); }
                }
            }
            _ => { *i += 1; }
        }
    }

    push_bytes(out, &name);
    push_bytes(out, &typ);
    out.extend_from_slice(&x.to_le_bytes());
    out.extend_from_slice(&y.to_le_bytes());
    out.extend_from_slice(&z.to_le_bytes());
    out.extend_from_slice(&w.to_le_bytes());
    out.extend_from_slice(&h.to_le_bytes());
    push_bytes(out, &geometry);
    push_bytes(out, &line_width);
    out.extend_from_slice(&(points.len() as u32).to_le_bytes());
    for p in &points { out.extend_from_slice(&p.to_le_bytes()); }
    out.extend_from_slice(&(props.len() as u16).to_le_bytes());
    for (k,v) in &props {
        push_bytes(out, k);
        match v {
            Val::Null => { out.push(0); }
            Val::Bool(vb) => { out.push(1); out.push(if *vb {1} else {0}); }
            Val::Int(n) => { out.push(2); out.extend_from_slice(&(*n as i64).to_le_bytes()); }
            Val::Float(f) => { out.push(3); out.extend_from_slice(&f.to_le_bytes()); }
            Val::Str(s) => { out.push(4); push_bytes(out, s); }
        }
    }
    let _ = has_line_width;
    true
}

#[derive(Clone)]
enum Val { Null, Bool(bool), Int(i32), Float(f64), Str(Vec<u8>) }

fn push_bytes(out: &mut Vec<u8>, s: &[u8]) {
    let len = u16::try_from(s.len()).unwrap_or(u16::MAX);
    out.extend_from_slice(&len.to_le_bytes());
    out.extend_from_slice(&s[..len as usize]);
}

fn skip_ws(b: &[u8], i: &mut usize) {
    while *i < b.len() {
        let c = b[*i];
        if c == b' ' || c == b'\n' || c == b'\r' || c == b'\t' { *i+=1; continue; }
        if c == b'-' && *i+1 < b.len() && b[*i+1] == b'-' {
            while *i < b.len() && b[*i] != b'\n' { *i+=1; }
            continue;
        }
        break;
    }
}
fn is_ident_start(c: u8) -> bool { (c>=b'A'&&c<=b'Z')||(c>=b'a'&&c<=b'z')||c==b'_' }
fn is_ident_part(c: u8) -> bool { is_ident_start(c)||(c>=b'0'&&c<=b'9') }
fn read_ident(b: &[u8], i: &mut usize) -> Vec<u8> {
    let st=*i; while *i<b.len() && is_ident_part(b[*i]) { *i+=1; }
    b[st..*i].to_vec()
}
fn read_string_bytes(b: &[u8], i: &mut usize) -> Vec<u8> {
    if *i>=b.len() { return Vec::new(); }
    if b[*i] != b'"' && b[*i] != b'\'' { return read_ident(b,i); }
    let quote=b[*i]; *i+=1;
    let mut s: Vec<u8> = Vec::new();
    while *i < b.len() {
        let c=b[*i]; *i+=1;
        if c==quote { break; }
        if c==b'\\' && *i < b.len() {
            let n=b[*i]; *i+=1;
            s.push(match n { b'n'=>b'\n', b'r'=>b'\r', b't'=>b'\t', b'\\'=>b'\\', b'"'=>b'"', b'\''=>b'\'', _=>n });
        } else { s.push(c); }
    }
    s
}
fn read_value_as_string_bytes(b: &[u8], i: &mut usize) -> Vec<u8> {
    skip_ws(b,i);
    if *i>=b.len() { return Vec::new(); }
    if b[*i] == b'"' || b[*i] == b'\'' { return read_string_bytes(b,i); }
    if b[*i] == b'-' || (b[*i]>=b'0' && b[*i]<=b'9') {
        let st=*i; if *i<b.len() && b[*i]==b'-' { *i+=1; }
        while *i<b.len() && ((b[*i]>=b'0'&&b[*i]<=b'9')||b[*i]==b'.') { *i+=1; }
        return b[st..*i].to_vec();
    }
    if is_ident_start(b[*i]) { return read_ident(b,i); }
    Vec::new()
}
fn read_int(b: &[u8], i: &mut usize) -> i32 {
    skip_ws(b,i);
    let st=*i;
    if *i<b.len() && b[*i]==b'-' { *i+=1; }
    let mut v: i64 = 0;
    let mut any=false;
    while *i<b.len() && b[*i]>=b'0' && b[*i]<=b'9' { any=true; v = v*10 + (b[*i]-b'0') as i64; *i+=1; }
    // skip decimal part if present
    if *i<b.len() && b[*i]==b'.' {
        *i+=1;
        while *i<b.len() && b[*i]>=b'0' && b[*i]<=b'9' { *i+=1; }
    }
    if !any { *i = st; return 0; }
    if b[st]==b'-' { -(v as i32) } else { v as i32 }
}
fn read_number_val(b: &[u8], i: &mut usize) -> Val {
    let st=*i;
    if *i<b.len() && b[*i]==b'-' { *i+=1; }
    let mut dot=false;
    while *i<b.len() {
        let c=b[*i];
        if c>=b'0'&&c<=b'9' { *i+=1; continue; }
        if c==b'.' && !dot { dot=true; *i+=1; continue; }
        break;
    }
    let s = std::str::from_utf8(&b[st..*i]).unwrap_or("0");
    if dot {
        Val::Float(s.parse::<f64>().unwrap_or(0.0))
    } else {
        Val::Int(s.parse::<i32>().unwrap_or(0))
    }
}
fn read_value(b: &[u8], i: &mut usize) -> Val {
    skip_ws(b,i);
    if *i>=b.len() { return Val::Null; }
    let c=b[*i];
    if c==b'"' || c==b'\'' { return Val::Str(read_string_bytes(b,i)); }
    if c==b'{' { return read_table_val(b,i); }
    if c==b'-' || (c>=b'0'&&c<=b'9') { return read_number_val(b,i); }
    if b[*i..].starts_with(b"true") { *i+=4; return Val::Bool(true); }
    if b[*i..].starts_with(b"false") { *i+=5; return Val::Bool(false); }
    if b[*i..].starts_with(b"nil") { *i+=3; return Val::Null; }
    if is_ident_start(c) { return Val::Str(read_ident(b,i)); }
    Val::Null
}
fn read_table_val(b: &[u8], i: &mut usize) -> Val {
    // Only used for nested values in properties; treat as null/map not expected deeply.
    // Skip table.
    skip_table(b,i);
    Val::Null
}
fn skip_table(b: &[u8], i: &mut usize) {
    if *i<b.len() && b[*i]==b'{' { *i+=1; }
    let mut depth=1i32;
    while *i<b.len() && depth>0 {
        let c=b[*i];
        if c==b'"' || c==b'\'' { let _=read_string_bytes(b,i); continue; }
        if c==b'{' { depth+=1; *i+=1; continue; }
        if c==b'}' { depth-=1; *i+=1; continue; }
        *i+=1;
    }
}
fn read_map(b: &[u8], i: &mut usize) -> Vec<(Vec<u8>, Val)> {
    let mut out = Vec::new();
    if *i>=b.len() || b[*i]!=b'{' { return out; }
    *i+=1; // {
    while *i < b.len() {
        skip_ws(b,i);
        if *i>=b.len() { break; }
        let c=b[*i];
        if c==b'}' { *i+=1; break; }
        if c==b',' { *i+=1; continue; }
        if is_ident_start(c) {
            let key = read_ident(b,i);
            skip_ws(b,i);
            if *i<b.len() && b[*i]==b'=' { *i+=1; }
            skip_ws(b,i);
            let val = read_value(b,i);
            out.push((key,val));
        } else {
            *i+=1;
        }
    }
    out
}
fn read_points(b: &[u8], i: &mut usize) -> Vec<i32> {
    let mut out = Vec::new();
    if *i>=b.len() || b[*i]!=b'{' { return out; }
    *i+=1;
    while *i < b.len() {
        skip_ws(b,i);
        if *i>=b.len() { break; }
        let c=b[*i];
        if c==b'}' { *i+=1; break; }
        if c==b',' { *i+=1; continue; }
        if c==b'-' || (c>=b'0'&&c<=b'9') { out.push(read_int(b,i)); }
        else { *i+=1; }
    }
    out
}
fn skip_value(b: &[u8], i: &mut usize) {
    skip_ws(b,i);
    if *i>=b.len() { return; }
    let c=b[*i];
    if c==b'"' || c==b'\'' { let _=read_string_bytes(b,i); return; }
    if c==b'{' { skip_table(b,i); return; }
    if c==b'-' || (c>=b'0'&&c<=b'9') { let _=read_number_val(b,i); return; }
    if b[*i..].starts_with(b"true") { *i+=4; return; }
    if b[*i..].starts_with(b"false") { *i+=5; return; }
    if b[*i..].starts_with(b"nil") { *i+=3; return; }
    if is_ident_start(c) { let _=read_ident(b,i); return; }
    *i+=1;
}
