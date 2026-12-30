import {useEffect, useState} from 'react';
import {createRoot} from 'react-dom/client';
import './style.css';

// 판정 코드를 한 곳에서 번역해 표와 필터가 같은 의미를 갖게 한다.
const reasons = {NO_PAYMENT:'결제 누락', NO_ORDER:'주문 누락', DUPLICATE:'중복 승인', MISMATCH:'금액 불일치', BAD_REFUND:'초과 환불'};
type Held = keyof typeof reasons;
type Daily = {business_day:string, store_id:number, reason:Held|'MATCH'|'PARTIAL'|'CANCELLED', line_count:number, net:number};
type Issue = {business_day:string, store_id:number, order_id:number, expected:number|null, actual:number|null, reason:Held};
const codes = Object.keys(reasons) as Held[];
const dates = Array.from({length:31},(_,i)=>'2026-01-'+String(i+1).padStart(2,'0'));
const number = (value:number|null) => value===null ? '—' : value.toLocaleString('ko-KR');
const count = (rows:Daily[]) => rows.reduce((sum,r)=>sum+r.line_count,0);
const net = (rows:Daily[]) => rows.reduce((sum,r)=>sum+r.net,0);

// 필터를 빠르게 바꿔도 이전 응답을 새 조건의 결과로 표시하지 않는다.
function useReport<T>(url:string) {
    const [result,setResult] = useState<{url:string,data?:T[],message?:string}>();
    const [attempt,retry] = useState(0);
    useEffect(()=>{
        const controller=new AbortController();
        const signal=controller.signal;
        if(url) fetch(url,{signal}).then(async response=>{
            if(response.status===503) throw Error('마감 집계가 끝나면 조회할 수 있습니다.');
            if(!response.ok) throw Error('조회에 실패했습니다. 잠시 후 다시 시도해 주세요.');
            const data=await response.json();
            if(!signal.aborted) setResult({url,data});
        }).catch(error=>{if(!signal.aborted) setResult({url,message:error.message})});
        return ()=>controller.abort();
    },[url,attempt]);
    const active=result?.url===url ? result : undefined;
    const state=<div role="status" className="state">{active?.message || '불러오는 중…'}
        {active?.message && <button onClick={()=>{setResult(undefined);retry(attempt+1)}}>다시 조회</button>}</div>;
    return {data:active?.data,state};
}

// 월 전체를 유지한 채 선택한 영업일만 강조한다. 막대를 누르면 아래 보류 목록까지 좁혀진다.
function Trend({rows,day,select}:{rows:Daily[],day:string,select:(value:string)=>void}) {
    const amounts=dates.map(d=>net(rows.filter(r=>r.business_day===d)));
    const [delta,setDelta]=useState(true);
    const average=Math.round(net(rows)/dates.length);
    const values=amounts.map(n=>delta ? n-average : n);
    const max=Math.max(1,...values.map(Math.abs));
    const [hover,setHover]=useState('');
    const focus=hover||day;
    const peak=amounts.indexOf(Math.max(...amounts));
    return <section className="trend">
        <div className="row"><h2>일별 정산액</h2><button className="switch" aria-pressed={delta}
            onClick={()=>setDelta(!delta)}>{delta?'총액 보기':'평균 대비 보기'}</button></div>
        <p aria-live="polite">{focus ? Number(focus.slice(-2))+'일 · '+number(amounts[dates.indexOf(focus)])+'원'
            : delta ? '중앙선은 하루 평균 '+number(average)+'원' : '최고 '+(peak+1)+'일 · '+number(amounts[peak])+'원'}</p>
        <div className={delta?'plot delta':'plot'} onMouseLeave={()=>setHover('')}>
            {dates.map((d,i)=><button key={d} aria-label={(i+1)+'일 '+number(amounts[i])+'원'} aria-pressed={day===d}
                onMouseEnter={()=>setHover(d)} onFocus={()=>setHover(d)} onBlur={()=>setHover('')}
                onClick={()=>select(day===d?'':d)}>
                <span className={values[i]<0?'below':''} style={{height:Math.abs(values[i])/max*(delta?50:100)+'%'}}/>
                <small>{i===0||i===30||(i<29&&(i+1)%5===0) ? i+1 : ''}</small>
            </button>)}
        </div>
    </section>;
}

// XLSX는 현재 페이지가 아닌 같은 필터의 전체 보류 건을 내려받는다.
function Issues({filter,total,page,setPage}:{filter:string,total:number,page:number,setPage:(n:number)=>void}) {
    const report=useReport<Issue>('/api/issues?'+filter+'&page='+page);
    const pages=Math.max(1,Math.ceil(total/20));
    return <section className="issues">
        <div className="row"><h2>보류 내역 <em>{number(total)}건</em></h2>
        {total>0 && <a href={'/api/issues.xlsx?'+filter} download>
            <svg width="16" height="16" viewBox="0 0 20 20" stroke="currentColor" strokeWidth="1.7" fill="none"><path d="M10 2v11m-5-5 5 5 5-5M3 13v4h14v-4"/></svg> 엑셀 다운로드</a>}</div>
        {!report.data ? report.state : total===0 ? <div className="state">선택한 조건에 보류된 내역이 없습니다.</div> : <>
        <div className="scroll" tabIndex={0} role="region" aria-label="보류 내역 표">
        <table><thead><tr>{['영업일','매장','주문 ID','주문 순액 (원)','결제 순액 (원)','보류 사유'].map(h=><th key={h}>{h}</th>)}</tr></thead>
        <tbody>{report.data.map(r=><tr key={r.store_id+'-'+r.order_id}>
            <td>{r.business_day}</td><td>매장 {r.store_id}</td><td>#{r.order_id}</td>
            <td>{number(r.expected)}</td><td>{number(r.actual)}</td><td><span>{reasons[r.reason]}</span></td>
        </tr>)}</tbody></table></div>
        <footer><small>— 표시는 원본 내역이 없다는 뜻입니다.</small>
            <div><button disabled={!page} onClick={()=>setPage(page-1)}>이전</button>
            <strong aria-live="polite">{page+1} / {number(pages)}</strong>
            <button disabled={page+1>=pages} onClick={()=>setPage(page+1)}>다음</button></div>
        </footer></>}
    </section>;
}

function Dashboard({data}:{data:Daily[]}) {
    const [store,setStore]=useState('0'),[day,setDay]=useState('');
    const [reason,setReason]=useState<Held|'ALL'>('ALL'),[page,setPage]=useState(0);
    const month=data.filter(r=>store==='0'||r.store_id===Number(store));
    const rows=month.filter(r=>!day||r.business_day===day);
    const held=rows.filter(r=>Object.hasOwn(reasons,r.reason));
    const total=count(held.filter(r=>reason==='ALL'||reason===r.reason));
    const params=new URLSearchParams({store,reason});
    if(day) params.set('day',day);
    const select=(d:string)=>{setDay(d);setPage(0)};
    return <>
        <div className="row heading"><div><h1>정산 대사</h1><p>2026년 1월 · 한국 영업일 기준</p></div>
            <div className="filters">
                <select aria-label="매장" value={store} onChange={e=>{setStore(e.target.value);setPage(0)}}>
                    <option value="0">전체 매장</option>{[1,2,3].map(id=><option key={id} value={id}>매장 {id}</option>)}
                </select>
                <select aria-label="영업일" value={day} onChange={e=>select(e.target.value)}>
                    <option value="">한 달 전체</option>{dates.map((d,i)=><option key={d} value={d}>1월 {i+1}일</option>)}
                </select>
                <button onClick={()=>{setStore('0');select('');setReason('ALL')}}>초기화</button>
            </div>
        </div>
        <section className="metrics" aria-label="정산 요약">
            <div><span>정산 대상 금액</span><b>{number(net(rows))}<small> 원</small></b></div>
            <div><span>대사 건수</span><b>{number(count(rows))}<small> 건</small></b></div>
            <div><span>보류 건수</span><b>{number(count(held))}<small> 건</small></b></div>
            <div><span>부분 환불 / 전액 취소</span><b>{number(count(rows.filter(r=>r.reason==='PARTIAL')))} / {number(count(rows.filter(r=>r.reason==='CANCELLED')))}<small> 건</small></b></div>
        </section>
        <div className="charts">
            <Trend rows={month} day={day} select={select}/>
            <section className="breakdown">
                <div className="row"><h2>보류 사유</h2><button aria-pressed={reason==='ALL'} onClick={()=>{setReason('ALL');setPage(0)}}>전체 보기</button></div>
                {codes.map(code=>{
                    const n=count(held.filter(r=>r.reason===code));
                    return <button key={code} aria-pressed={reason===code} onClick={()=>{setReason(reason===code?'ALL':code);setPage(0)}}>
                        {reasons[code]}<span><i style={{width:n/Math.max(count(held),1)*100+'%'}}/></span><b>{number(n)}건</b></button>
                })}
            </section>
        </div>
        <Issues filter={params.toString()} total={total} page={page} setPage={setPage}/>
    </>;
}

// 대사 결과가 공개되기 전에는 정산액을 0원으로 그리지 않는다.
function App(){
    const report=useReport<Daily>('/api/summary');
    return <><header><div className="row wrap">
        <strong><svg width="28" height="28" viewBox="0 0 28 28" fill="currentColor"><path d="M2 8 14 1l12 7-12 7zM2 13l12 7 12-7v6l-12 7-12-7z"/></svg>SettlementFlow</strong>
        <span>합성 데이터</span></div></header>
        <main className="wrap">{report.data ? <Dashboard data={report.data}/> : report.state}</main></>;
}
createRoot(document.getElementById('root')!).render(<App/>);
