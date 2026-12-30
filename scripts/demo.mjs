// 다른 프로젝트의 볼륨과 환경 파일을 재사용하지 않는다. down은 마감 원본을 보존한다.
import {randomBytes} from 'node:crypto';
import {existsSync,writeFileSync} from 'node:fs';
import {execFileSync} from 'node:child_process';
import {fileURLToPath} from 'node:url';
const root=fileURLToPath(new URL('../',import.meta.url));
const file=new URL('../.env',import.meta.url);
const commands={up:['up','-d','--build','--wait','--wait-timeout','540'],down:['down'],ps:['ps']};
const action=process.argv[2];
if(!Object.hasOwn(commands,action)) throw Error('node scripts/demo.mjs up | ps | down');
if(!existsSync(file)){
    if(action!=='up') throw Error('먼저 up을 실행하세요.');
    writeFileSync(file,'SF_PASSWORD='+randomBytes(32).toString('hex')+'\n',{flag:'wx',mode:0o600});
}
execFileSync('docker',['compose','-p','settlementflow',...commands[action]],{cwd:root,stdio:'inherit'});
