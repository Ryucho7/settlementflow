// 기본 100만 건 시나리오의 독립적인 기대값이다. 실제 결제나 쓰기 요청을 사용하지 않는다.
import assert from 'node:assert/strict';
const port=Number(process.env.SF_PORT??18160);
const origin='http://127.0.0.1:'+port;
async function read(path) {
    const response=await fetch(origin+path,{redirect:'error'});
    assert.equal(response.status,200,path);
    return response.json();
}
const daily=await read('/api/summary');
const totals={};
let net=0;
for(const row of daily){
    assert.match(row.business_day,/^2026-01-(0[1-9]|[12][0-9]|3[01])$/);
    totals[row.reason]=(totals[row.reason]??0)+row.line_count;
    net+=row.net;
    if(!['MATCH','PARTIAL'].includes(row.reason)) assert.equal(row.net,0);
}
assert.deepEqual(totals,{MATCH:940000,PARTIAL:10000,CANCELLED:10000,NO_PAYMENT:10000,
    NO_ORDER:10000,DUPLICATE:10000,MISMATCH:10000,BAD_REFUND:10000});
assert.equal(net,9470000000);
assert.equal(new Set(daily.map(r=>r.business_day+'-'+r.store_id)).size,93);
// 5만 건의 마지막 페이지와 다음 빈 페이지가 정확히 갈리는지 본다.
assert.equal((await read('/api/issues?page=2499')).length,20);
assert.equal((await read('/api/issues?page=2500')).length,0);
const sample=await read('/api/issues?store=2&day=2026-01-02&reason=NO_PAYMENT');
assert.equal(sample[0].order_id,1);
assert.equal(sample[0].actual,null);
console.log({totals,net,days:31,stores:3});
